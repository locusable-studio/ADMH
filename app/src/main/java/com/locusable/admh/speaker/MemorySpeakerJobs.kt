package com.locusable.admh.speaker

import android.content.ContentValues
import android.content.Context
import android.util.AtomicFile
import androidx.work.*
import com.locusable.admh.application.memory.NightlyDailySummaryWorker
import com.locusable.admh.application.memory.TopicSummaryWorker
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences
import com.locusable.admh.domain.memory.MemorySegment
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import com.locusable.admh.work.WorkQueue

internal enum class SpeakerQueueState { IDLE, PROCESSING, REGISTRATION_REQUIRED, RETRYING }

internal object MemorySpeakerJobs {
    val state = kotlinx.coroutines.flow.MutableStateFlow(SpeakerQueueState.IDLE)
    private data class RegistrationBlock(val path: String, val revision: Long)
    @Volatile private var registrationBlock: RegistrationBlock? = null
    private val lock = Mutex()
    private fun directory(context: Context) = com.locusable.admh.data.AppStorage.directory(context, "tasks/speaker").apply { mkdirs() }
    fun pendingBytes(context: Context) = directory(context).listFiles().orEmpty().sumOf { it.length() }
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
    private fun blocked(context: Context): Boolean =
        registrationBlock == RegistrationBlock(context.filesDir.absolutePath, SpeakerStore.changes.value) &&
            SpeakerRecognitionPreferences.enabledSince(context) >= 0
    fun kick(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
        if (blocked(context)) return
        WorkQueue.enqueue<MemorySpeakerWorker>(context, "memory-speaker", policy, delaySeconds = 2)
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
        if (blocked(context)) {
            state.value = SpeakerQueueState.REGISTRATION_REQUIRED
            return@withLock false
        }
        registrationBlock = null
        state.value = SpeakerQueueState.PROCESSING
        val folder=directory(context)
        var batches = 0
        while (batches++ < 8) {
            currentCoroutineContext().ensureActive()
            val files=folder.listFiles().orEmpty().filter { it.extension=="json" && !File(folder,"${it.nameWithoutExtension}.failed").exists() }.sortedBy { it.name }
            if (files.isEmpty()) { state.value = SpeakerQueueState.IDLE; return@withLock false }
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
                val profileRevision = SpeakerStore.changes.value
                val spans = try {
                    identifyEnabledAudio(samples,first.start,
                        { SpeakerRecognitionPreferences.enabledSince(context) },identify)
                } catch (_: SpeakerProfilesUnavailable) {
                    if (profileRevision != SpeakerStore.changes.value) return@withLock true
                    registrationBlock = RegistrationBlock(context.filesDir.absolutePath, profileRevision)
                    state.value = SpeakerQueueState.REGISTRATION_REQUIRED
                    android.util.Log.w("MemorySpeaker", "Registration unavailable; queued audio retained until profiles change")
                    return@withLock false
                } catch (error: CancellationException) { throw error }
                catch (error: Exception) { state.value = SpeakerQueueState.RETRYING; throw error }
                android.util.Log.i("MemorySpeaker","jobs=${batch.size} audioMs=${samples.size/16} elapsedMs=${android.os.SystemClock.elapsedRealtime()-began}")
                if (SpeakerRecognitionPreferences.enabledSince(context) == enabledSince) {
                    val matches = buildList {
                        for (job in batch) {
                            val rows = job.meta.getJSONArray("rows")
                            for (i in 0 until rows.length()) {
                                val row = rows.getJSONObject(i)
                                val start = ((row.getLong("started_at") - first.start) * 16).toInt()
                                val end = ((row.getLong("ended_at") - first.start) * 16).toInt()
                                add(row.getString("id") to matchForRange(start, end, spans))
                            }
                        }
                    }
                    val (daily, topics) = storeMatches(context, matches, enabledSince)
                    if (daily) NightlyDailySummaryWorker.recover(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
                    if (topics) TopicSummaryWorker.enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE)
                    android.util.Log.i("MemorySpeaker", "rows=${matches.size} matchedRows=${matches.count { it.second.status == "matched" }} spans=${spans.size} matchedSpans=${spans.count { it.match.status == "matched" }}")
                }
            }
            batch.forEach {
                AtomicFile(it.file).delete()
                AtomicFile(File(folder,"${it.file.nameWithoutExtension}.pcm")).delete()
            }
        }
        return@withLock true
    }
    internal suspend fun storeMatches(context: Context, matches: List<Pair<String, SpeakerMatch>>, enabledSince: Long): Pair<Boolean, Boolean> {
        val (changed, daily, topics) = SessionStore.locked(context) { db -> db.inTransaction {
            if (SpeakerRecognitionPreferences.enabledSince(context) != enabledSince) return@inTransaction Triple(false, false, false)
            var changed = false
            val confirmed = buildList<MemorySegment> {
                for ((id, match) in matches) {
                    val valid = match.id?.takeIf { key -> rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(key)).use { it.moveToFirst() } }
                    val status = if (match.status == "matched" && valid == null) "unidentified" else match.status
                    val updated = update("ambient_memory", ContentValues().apply {
                        put("speaker_id", valid)
                        put("speaker_status", status)
                        put("speaker_score", match.score)
                        put("speaker_self_coverage", match.selfCoverage)
                    }, "id=? AND speaker_status='disabled'", arrayOf(id)) > 0
                    if (updated) {
                        changed = true
                        if (valid == SpeakerStore.SELF_ID && status == "matched" && match.hasFullSelfCoverage) {
                            MemoryStore.read(this@inTransaction, id)?.takeIf { it.hasConfirmedSelfSpeech }?.let(::add)
                        }
                    }
                }
            }
            val daily = DailyMemoryStore.refreshAfterTranscription(this, confirmed, System.currentTimeMillis(),
                java.time.ZoneId.systemDefault(), selfSpeechChanged = true)
            val topics = ClosedTopicSummaries.refreshAfterSelfRecognition(this, confirmed.map { it.id })
            Triple(changed, daily, topics)
        } }
        if (changed) MemoryStore.changes.update { it + 1 }
        if (daily) DailyMemoryStore.changes.update { it + 1 }
        if (topics) MemoryTopics.changes.update { it + 1 }
        return daily to topics
    }
}

class MemorySpeakerWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = try {
        if (MemorySpeakerJobs.drain(applicationContext)) MemorySpeakerJobs.kick(applicationContext)
        Result.success()
    } catch (error: CancellationException) { throw error }
      catch (_: Exception) { Result.retry() }
      catch (_: LinkageError) { Result.retry() }
}
