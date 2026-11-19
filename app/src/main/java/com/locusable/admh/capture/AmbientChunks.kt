package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryTextSegments
import com.locusable.admh.domain.memory.MemoryTranscriptQuality
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.settings.AmbientAudioPreferences

import android.content.Context
import com.locusable.admh.speaker.*
import com.locusable.admh.domain.text.hasTranscriptContent
import android.util.AtomicFile
import androidx.work.*
import com.locusable.admh.speech.*
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import com.locusable.admh.work.WorkQueue

internal class AmbientChunk private constructor(private val folder: File, val id: String) : java.io.Closeable {
    val pcm = File(folder, "$id.pcm")
    private val metadata = AtomicFile(File(folder, "$id.json"))
    private var stream: FileOutputStream? = null
    private var syncedAt = 0L
    private var encodingBuffer = ByteBuffer.allocate(3200).order(ByteOrder.LITTLE_ENDIAN)
    fun append(samples: ShortArray, count: Int) {
        require(count in 0..samples.size)
        if (encodingBuffer.capacity() < count * 2)
            encodingBuffer = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        val bytes = encodingBuffer
        bytes.clear()
        repeat(count) { bytes.putShort(samples[it]) }
        val output = stream ?: FileOutputStream(pcm, true).also { stream = it }
        output.write(bytes.array(), 0, count * 2)
        if (System.currentTimeMillis() - syncedAt >= 1000) { output.fd.sync(); syncedAt = System.currentTimeMillis() }
    }
    fun markContinuation() {
        val json = JSONObject(String(metadata.readFully(), Charsets.UTF_8)).put("continuation", true)
        val output = metadata.startWrite()
        try { output.write(json.toString().toByteArray()); metadata.finishWrite(output) }
        catch (error: Throwable) { metadata.failWrite(output); throw error }
    }
    override fun close() {
        try { stream?.let { try { it.fd.sync() } finally { it.close() } }; stream = null }
        finally { active.remove(id) }
    }
    private fun quarantine() {
        val marker = AtomicFile(File(folder, "$id.failed"))
        val output = marker.startWrite()
        try { output.write("invalid-chunk".toByteArray()); marker.finishWrite(output) }
        catch (error: Throwable) { marker.failWrite(output); throw error }
        android.util.Log.w("AmbientTranscription", "Invalid chunk isolated; original files retained")
    }
    private fun finish(context: Context) {
        if (pcm.exists()) {
            if (AmbientAudioPreferences.deleteAfterTranscription(context)) {
                check(pcm.delete())
            } else {
                val archive = AppStorage.directory(context, "recordings/retained")
                check(pcm.renameTo(File(archive, pcm.name)))
            }
        }
        metadata.delete()
    }
    companion object {
        const val MAX_DURATION_MILLIS = 60_000L
        const val MAX_SAMPLES = 16_000 * 60
        private val active = ConcurrentHashMap.newKeySet<String>()
        private val processing = Mutex()
        private val retention = Mutex()
        suspend fun setDeleteAfterTranscription(context: Context, enabled: Boolean) = withContext(Dispatchers.IO + NonCancellable) {
            retention.withLock {
                if (enabled) {
                    val archive = AppStorage.directory(context, "recordings/retained")
                    checkNotNull(archive.listFiles()).forEach { file ->
                        if (file.isFile && file.extension == "pcm") check(file.delete() || !file.exists())
                    }
                }
                AmbientAudioPreferences.setDeleteAfterTranscription(context, enabled)
            }
        }
        private fun directory(context: Context) = com.locusable.admh.data.AppStorage.directory(context, "recordings/ambient").apply { mkdirs() }
        fun pending(context: Context): List<String> = directory(context).listFiles().orEmpty()
            .filter { it.extension == "json" && it.nameWithoutExtension !in active && !File(it.parentFile, "${it.nameWithoutExtension}.failed").exists() }.map { it.nameWithoutExtension }.sorted()
        fun pendingBytes(context: Context): Long = directory(context).listFiles().orEmpty().sumOf { it.length() }
        suspend fun transcriptionCutoff(context: Context, cutoff: Long): Long = processing.withLock {
            val folder = directory(context)
            val files = folder.listFiles() ?: return@withLock 0L
            val chunkStarts = active.asSequence().plus(files.asSequence()
                .filter { it.extension == "json" || it.name.endsWith(".json.bak") || it.name.endsWith(".json.new") }
                .map { it.name.substringBefore(".json") }
                .filter { !File(folder, "$it.failed").exists() })
                .mapNotNull { it.substringBefore('-').toLongOrNull() }
            val tailStarts = files.asSequence().filter { it.name.startsWith("aligned-") && it.extension == "state" }
                .map { file ->
                    runCatching {
                        val state = JSONObject(String(AtomicFile(file).readFully()))
                        if (state.has("pcm")) state.getLong("started_at") else cutoff
                    }.getOrDefault(0L)
                }
            (chunkStarts + tailStarts).fold(cutoff) { boundary, startedAt -> minOf(boundary, startedAt) }
        }
        fun create(context: Context, session: String, startedAt: Long): AmbientChunk {
            val chunk = AmbientChunk(directory(context), "$startedAt-${UUID.randomUUID()}")
            active.add(chunk.id)
            val file = chunk.metadata.startWrite()
            try {
                file.write(JSONObject().put("session", session).put("started_at", startedAt).toString().toByteArray())
                chunk.metadata.finishWrite(file)
            } catch (error: Throwable) { active.remove(chunk.id); chunk.metadata.failWrite(file); throw error }
            return chunk
        }
        fun finishInterruptedSessions(context: Context) {
            val sessions = linkedSetOf<String>()
            directory(context).listFiles().orEmpty().filter { it.extension == "json" || it.extension == "state" }.forEach { file ->
                val meta = runCatching { JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8)) }.getOrNull()
                if (meta != null && meta.optString("session").isNotBlank()) sessions.add(meta.getString("session"))
            }
            sessions.forEach { session ->
                val end = create(context, session, System.currentTimeMillis())
                end.close()
            }
        }
        fun enqueue(context: Context, id: String) {

            WorkQueue.enqueue<AmbientTranscriptionWorker>(context, "ambient-$id", data = workDataOf("chunk" to id))
        }
        suspend fun processAligned(context: Context, id: String,
            recognize: suspend (FloatArray) -> TimedTranscript = { SenseVoiceEngine.transcribeTimed(SpeechModelStore.get(context),it) },
            segment: (FloatArray) -> SpeechSegment? = { samples -> SpeechSegmenter.create(context).use { it.accept(samples,samples.size); it.finish(samples.size) } },
            enqueueSpeakers: suspend (String,FloatArray,Long,String,Long,List<MemorySegment>) -> Unit = { key,audio,start,session,enabled,rows ->
                MemorySpeakerJobs.enqueue(context,key,audio,start,session,enabled,rows)
            },
            analyzeSpeakers: suspend (FloatArray) -> List<SpeakerSpan> = { SpeakerEngine.analyzeForTranscription(context, it) },
        ): Boolean {
            require(id.matches(Regex("[0-9]+-[a-fA-F0-9-]{36}")))
            val chunk=AmbientChunk(directory(context),id)
            val existing = if (chunk.metadata.baseFile.exists()) try { JSONObject(String(chunk.metadata.readFully())) }
                catch (_: org.json.JSONException) { chunk.quarantine(); return true } else null
            if (existing != null && (existing.optString("session").isBlank() || existing.optLong("started_at",-1)<0)) {
                chunk.quarantine(); return true
            }
            return processing.withLock {
                if (id in active) return@withLock false
                if (!chunk.metadata.baseFile.exists() || File(chunk.folder,"$id.failed").exists()) return@withLock true
                val meta=JSONObject(String(chunk.metadata.readFully()))
                val session=meta.getString("session")
                if (pending(context).any { earlier -> earlier<id && runCatching {
                    JSONObject(String(AtomicFile(File(directory(context),"$earlier.json")).readFully())).optString("session")==session
                }.getOrDefault(false) }) return@withLock false
                val tailFile=AtomicFile(File(directory(context),"aligned-${UUID.nameUUIDFromBytes(session.toByteArray())}.state"))
                var prepared=meta.optJSONObject("aligned_prepared")
                if (prepared==null) {
                    val bytes=if(chunk.pcm.exists()) chunk.pcm.readBytes() else ByteArray(0)
                    if (bytes.size>MAX_SAMPLES*2 || bytes.size%2!=0) { chunk.quarantine(); return@withLock true }
                    val tail=if(tailFile.baseFile.exists()) JSONObject(String(tailFile.readFully())) else JSONObject()
                    val prefix=if(tail.has("pcm")) android.util.Base64.decode(tail.getString("pcm"),android.util.Base64.NO_WRAP) else ByteArray(0)
                    check(prefix.size<=MAX_SAMPLES*2 && prefix.size%2==0)
                    val input=ByteBuffer.wrap(prefix+bytes).order(ByteOrder.LITTLE_ENDIAN)
                    val samples=FloatArray(input.remaining()/2) { input.short/32768f }
                    val started=if(prefix.isNotEmpty()) tail.getLong("started_at") else meta.getLong("started_at")
                    val voice=if(samples.isEmpty()) null else segment(samples)
                    val rows=org.json.JSONArray()
                    var nextTail=JSONObject().put("session",session)
                    var audio=FloatArray(0)
                    var audioStart=started
                    val enabledSince=com.locusable.admh.data.settings.SpeakerRecognitionPreferences.enabledSince(context)
                    if(voice!=null && MemoryTranscriptQuality.audible(samples,voice.start,voice.end)) {
                        audio=samples.copyOfRange(voice.start,voice.end)
                        audioStart=started+voice.start/16
                        val skip=(tail.optInt("skip_samples")-voice.start).coerceAtLeast(0)
                        val shouldAnalyze = enabledSince >= 0 && audioStart >= enabledSince
                        val speakers = if (shouldAnalyze) try {
                            analyzeSpeakers(audio)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            android.util.Log.w("AudioPipeline", "Speaker split unavailable", error)
                            emptyList()
                        } catch (error: LinkageError) {
                            android.util.Log.w("AudioPipeline", "Speaker split unavailable", error)
                            emptyList()
                        } else emptyList()
                        val retainedFrom = if (skip < audio.size) {
                            val result = recognize(audio)
                            val window = transcriptWindow(result, audio.size, meta.optBoolean("continuation"), skip)
                            android.util.Log.i("AudioPipeline","audioMs=${audio.size/16} aligned=${result.aligned} parts=${result.parts.size} retained=${window.retainedFrom!=null}")
                            timedSentences(window.committed).forEach { part ->
                                val index = rows.length()
                                val speaker = if (speakers.isEmpty()) SpeakerMatch()
                                    else if (result.aligned) matchForRange(part.start, part.end, speakers)
                                    else SpeakerMatch(status = "unidentified")
                                rows.put(MemorySegment(if (index == 0) id else "$id:$index", session,
                                    audioStart + part.start / 16, audioStart + part.end / 16, part.text, speaker,
                                    audioTags = result.audioTags).json())
                            }
                            window.retainedFrom
                        } else null
                        retainedFrom?.let { from ->
                            val retainFrom = (voice.start + from - 1600).coerceAtLeast(0)
                            val buffer = ByteBuffer.allocate((samples.size - retainFrom) * 2).order(ByteOrder.LITTLE_ENDIAN)
                            for (i in retainFrom until samples.size) buffer.putShort((samples[i] * 32768f).toInt().coerceIn(-32768, 32767).toShort())
                            nextTail = nextTail.put("started_at", started + retainFrom / 16)
                                .put("skip_samples", voice.start + from - retainFrom)
                                .put("pcm", android.util.Base64.encodeToString(buffer.array(), android.util.Base64.NO_WRAP))
                        }
                    }
                    val speakerBytes=ByteBuffer.allocate(audio.size*2).order(ByteOrder.LITTLE_ENDIAN)
                    audio.forEach { speakerBytes.putShort((it*32768f).toInt().coerceIn(-32768,32767).toShort()) }
                    prepared=JSONObject().put("rows",rows).put("tail",nextTail).put("audio_start",audioStart)
                        .put("enabled_since",enabledSince).put("speaker_pcm",android.util.Base64.encodeToString(speakerBytes.array(),android.util.Base64.NO_WRAP))
                    meta.put("aligned_prepared",prepared)
                    val out=chunk.metadata.startWrite()
                    try { out.write(meta.toString().toByteArray()); chunk.metadata.finishWrite(out) }
                    catch(error: Throwable) { chunk.metadata.failWrite(out); throw error }
                }
                val rowJson=prepared.getJSONArray("rows")
                val preparedEnabledSince = prepared.getLong("enabled_since")
                val recognitionStillEnabled = preparedEnabledSince >= 0 && preparedEnabledSince ==
                    com.locusable.admh.data.settings.SpeakerRecognitionPreferences.enabledSince(context)
                val rows=(0 until rowJson.length()).map { index ->
                    val row=rowJson.getJSONObject(index)
                    MemorySegment(row.getString("id"),session,row.getLong("started_at"),row.getLong("ended_at"),row.getString("text"),
                        if (recognitionStillEnabled) SpeakerMatch.from(row.optJSONObject("speaker")) else SpeakerMatch(),
                        audioTags = AudioTags.fromJson(row.optJSONObject("audio_tags")))
                }.filter { hasTranscriptContent(it.text) }
                MemoryStore.saveSegments(context,rows)
                val speakerBytes=android.util.Base64.decode(prepared.getString("speaker_pcm"),android.util.Base64.NO_WRAP)
                val buffer=ByteBuffer.wrap(speakerBytes).order(ByteOrder.LITTLE_ENDIAN)
                enqueueSpeakers(id,FloatArray(speakerBytes.size/2) { buffer.short/32768f },
                    prepared.getLong("audio_start"),session,preparedEnabledSince,rows.filter { it.speaker.status == "disabled" })
                val next=prepared.getJSONObject("tail")
                val out=tailFile.startWrite()
                try { out.write(next.toString().toByteArray()); tailFile.finishWrite(out) }
                catch(error: Throwable) { tailFile.failWrite(out); throw error }
                retention.withLock { chunk.finish(context) }
                if(!next.has("pcm")) tailFile.delete()
                true
            }
        }


    }
}

class AmbientTranscriptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return retryTranscription()
        val id = inputData.getString("chunk")
        val recovering = inputData.getBoolean("recover", false)
        if (id == null && !recovering) return Result.failure()
        return try {
            val model = SpeechModelStore.get(applicationContext)
            if (model.state.value != ModelState.Ready) return retryTranscription()
            val done = withContext(Dispatchers.IO) {
                val pending = if (recovering) AmbientChunk.pending(applicationContext) else listOf(checkNotNull(id))
                pending.all { chunk ->
                    try {
                        AmbientChunk.processAligned(applicationContext, chunk)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        android.util.Log.w("AmbientTranscription", "Failed to transcribe $chunk", error)
                        throw error
                    }
                }
            }
            if (done) Result.success() else retryTranscription()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { retryTranscription() }
        catch (e: LinkageError) { android.util.Log.w("AmbientTranscription", "chunk=$id retry", e); retryTranscription() }
    }
    private suspend fun retryTranscription(): Result {
        if (runAttemptCount < 3 && !inputData.getBoolean("cappedRetry", false)) return Result.retry()

        val chunk = inputData.getString("chunk")
        val name = if (chunk == null) "ambient-transcription-recovery" else "ambient-$chunk"
        val next = OneTimeWorkRequestBuilder<AmbientTranscriptionWorker>()
            .setInputData(Data.Builder().putAll(inputData).putBoolean("cappedRetry", true).build())
            .setInitialDelay(4, java.util.concurrent.TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(applicationContext)
            .enqueueUniqueWork(name, ExistingWorkPolicy.APPEND_OR_REPLACE, next)
            .await()
        return Result.success()
    }
}
