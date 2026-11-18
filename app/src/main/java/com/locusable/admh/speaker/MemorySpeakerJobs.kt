package com.locusable.admh.speaker

import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences
import com.locusable.admh.domain.memory.MemorySegment
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal enum class SpeakerQueueState { IDLE, PROCESSING, REGISTRATION_REQUIRED, RETRYING }

internal object MemorySpeakerJobs {
    val state = kotlinx.coroutines.flow.MutableStateFlow(SpeakerQueueState.IDLE)
    private var unavailableRevision: Long? = null
    private var unavailablePath: String? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val signals = Channel<Context>(Channel.CONFLATED)
    private val lock = Mutex()
    private fun directory(context: Context) = com.locusable.admh.data.AppStorage.directory(context, "tasks/speaker").apply { mkdirs() }
    fun pendingBytes(context: Context) = directory(context).listFiles().orEmpty().sumOf { it.length() }
    init {
        scope.launch {
            for (context in signals) {
                delay(1500)
                try { drain(context) }
                catch (error: CancellationException) { throw error }
                catch (error: Exception) { android.util.Log.w("MemorySpeaker", "Audio retained for retry", error) }
                catch (error: LinkageError) { android.util.Log.w("MemorySpeaker", "Native failure; audio retained for retry", error) }
            }
        }
    }
    suspend fun enqueue(context: Context, id: String, samples: FloatArray, startedAt: Long,
        session: String, enabledSince: Long, rows: List<MemorySegment>, schedule: Boolean = true) {
        if (rows.isEmpty() || enabledSince < 0 || startedAt + samples.size / 16 <= enabledSince) return
        val folder = directory(context)
        val metadata = AtomicFile(File(folder, "$id.json"))
        if (!metadata.baseFile.exists()) {
            val pcm = AtomicFile(File(folder, "$id.pcm"))
            val bytes = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            samples.forEach { bytes.putShort((it * 32768f).toInt().coerceIn(-32768,32767).toShort()) }
            write(pcm, bytes.array())
            write(metadata, JSONObject().put("started_at", startedAt).put("session",session)
                .put("enabled_since",enabledSince).put("rows",JSONArray(rows.map { it.json() })).toString().toByteArray())
        }
        if (schedule) kick(context)
    }
    fun kick(context: Context) {
        signals.trySend(context.applicationContext)
        WorkManager.getInstance(context).enqueueUniqueWork("memory-speaker", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<MemorySpeakerWorker>().setInitialDelay(2,java.util.concurrent.TimeUnit.SECONDS).build())
    }
    private fun write(file: AtomicFile, bytes: ByteArray) {
        val out=file.startWrite()
        try { out.write(bytes); file.finishWrite(out) }
        catch (error: Throwable) { file.failWrite(out); throw error }
    }
    private data class Job(val file: File, val meta: JSONObject, val samples: FloatArray) {
        val start = meta.getLong("started_at")
        val end = start + (samples.size + 15) / 16
    }
    suspend fun drain(context: Context, identify: suspend (FloatArray) -> List<SpeakerSpan> = { SpeakerEngine.identify(context,it) }) = lock.withLock {
        if (unavailablePath == context.filesDir.absolutePath && unavailableRevision == SpeakerStore.changes.value && SpeakerRecognitionPreferences.enabledSince(context) >= 0) {
            state.value = SpeakerQueueState.REGISTRATION_REQUIRED
            return@withLock
        }
        unavailableRevision = null
        state.value = SpeakerQueueState.PROCESSING
        val folder=directory(context)
        var batches = 0
        while (batches++ < 8) {

            currentCoroutineContext().ensureActive()
            val files=folder.listFiles().orEmpty().filter { it.extension=="json" && !File(folder,"${it.nameWithoutExtension}.failed").exists() }.sortedBy { it.name }
            if (files.isEmpty()) { state.value = SpeakerQueueState.IDLE; return@withLock }
            val batch=mutableListOf<Job>()
            for (file in files) {
                val job = try {
                    val meta=JSONObject(String(AtomicFile(file).readFully()))
                    val bytes=AtomicFile(File(folder,"${file.nameWithoutExtension}.pcm")).readFully()
                    require(bytes.size % 2 == 0 && bytes.size <= 2 * 16_000 * 75)
                    require(meta.getLong("started_at") >= 0 && meta.getString("session").isNotBlank())
                    meta.getLong("enabled_since")
                    val buffer=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                    val candidate=Job(file,meta,FloatArray(bytes.size/2) { buffer.short/32768f })
                    val rows=meta.getJSONArray("rows")
                    for (i in 0 until rows.length()) {
                        val row=rows.getJSONObject(i)
                        require(row.getString("id").isNotBlank())
                        require(row.getLong("started_at") >= candidate.start && row.getLong("ended_at") <= candidate.end &&
                            row.getLong("ended_at") >= row.getLong("started_at"))
                    }
                    candidate
                } catch (_: org.json.JSONException) {
                    File(folder,"${file.nameWithoutExtension}.failed").writeText("invalid-job")
                    continue
                } catch (_: IllegalArgumentException) {
                    File(folder,"${file.nameWithoutExtension}.failed").writeText("invalid-job")
                    continue
                }
                val first=batch.firstOrNull()
                val last=batch.lastOrNull()
                if (first != null && (job.meta.getString("session") != first.meta.getString("session") ||
                    job.meta.getLong("enabled_since") != first.meta.getLong("enabled_since") ||
                    job.start < last!!.end || job.start-last.end > 5000 || job.end-first.start > 60_000)) break
                batch.add(job)
                if (job.end - batch.first().start >= 30_000) break
            }
            if (batch.isEmpty()) continue
            val first=batch.first()
            val enabledSince=first.meta.getLong("enabled_since")
            if (SpeakerRecognitionPreferences.enabledSince(context) == enabledSince && enabledSince >= 0) {
                val samples=FloatArray(((batch.last().end-first.start)*16).toInt())
                batch.forEach { it.samples.copyInto(samples,((it.start-first.start)*16).toInt()) }
                val began=android.os.SystemClock.elapsedRealtime()
                val spans = try {
                    identifyEnabledAudio(samples,first.start,
                        { SpeakerRecognitionPreferences.enabledSince(context) },identify)
                } catch (_: SpeakerProfilesUnavailable) {
                    unavailableRevision = SpeakerStore.changes.value
                    unavailablePath = context.filesDir.absolutePath
                    state.value = SpeakerQueueState.REGISTRATION_REQUIRED
                    android.util.Log.w("MemorySpeaker", "Registration unavailable; queued audio retained until profiles change")
                    return@withLock
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { state.value = SpeakerQueueState.RETRYING; throw error }
                android.util.Log.i("MemorySpeaker","jobs=${batch.size} audioMs=${samples.size/16} elapsedMs=${android.os.SystemClock.elapsedRealtime()-began}")
                if (SpeakerRecognitionPreferences.enabledSince(context) == enabledSince) {
                    var matchedRows = 0
                    var totalRows = 0
                    batch.forEach { job ->
                        val rows=job.meta.getJSONArray("rows")
                        for (i in 0 until rows.length()) {
                            val row=rows.getJSONObject(i)
                            val start=((row.getLong("started_at")-first.start)*16).toInt()
                            val end=((row.getLong("ended_at")-first.start)*16).toInt()
                            val match=matchForRange(start,end,spans)
                            totalRows++
                            if (match.status == "matched") matchedRows++
                            update(context,row.getString("id"),match,enabledSince)
                        }
                    }
                    android.util.Log.i("MemorySpeaker", "rows=$totalRows matchedRows=$matchedRows spans=${spans.size} matchedSpans=${spans.count { it.match.status == "matched" }}")
                }
            }
            batch.forEach {
                AtomicFile(it.file).delete()
                AtomicFile(File(folder,"${it.file.nameWithoutExtension}.pcm")).delete()
            }
        }
        signals.trySend(context.applicationContext)
    }
    private suspend fun update(context: Context, id: String, match: SpeakerMatch, enabledSince: Long) {
        SessionStore.locked(context) { db ->
            if (SpeakerRecognitionPreferences.enabledSince(context) != enabledSince) return@locked
            val valid = match.id?.takeIf { key -> db.rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(key)).use { it.moveToFirst() } }
            val status=if (match.status=="matched" && valid==null) "unidentified" else match.status
            db.execSQL("UPDATE ambient_memory SET speaker_id=?,speaker_status=?,speaker_score=? WHERE id=? AND speaker_status='disabled'",
                arrayOf<Any?>(valid,status,match.score,id))
        }
        MemoryStore.changes.value++
    }
}

class MemorySpeakerWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = try {
        MemorySpeakerJobs.drain(applicationContext)
        Result.success()
    } catch (error: CancellationException) { throw error }
      catch (_: Exception) { Result.retry() }
      catch (_: LinkageError) { Result.retry() }
}
