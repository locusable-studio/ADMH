package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryTranscriptQuality
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.data.memory.MemoryStore

import android.content.Context
import com.locusable.admh.speaker.*
import com.locusable.admh.domain.text.hasTranscriptContent
import android.util.AtomicFile
import androidx.work.*
import com.locusable.admh.speech.*
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import com.locusable.admh.work.WorkQueue

// Unknown inference/IO failures are retryable, never evidence that an audio file is corrupt.
private class InvalidAmbientChunk(cause: Exception) : Exception(cause)
private inline fun <T> chunkData(read: () -> T): T = try {
    read()
} catch (error: org.json.JSONException) {
    throw InvalidAmbientChunk(error)
} catch (error: IllegalArgumentException) {
    throw InvalidAmbientChunk(error)
}

internal suspend fun drainAmbientChunks(
    ids: List<String>,
    process: suspend (String) -> Boolean,
    onFailure: (String, Exception) -> Unit = { _, _ -> },
    through: String? = null,
): Boolean {
    for (id in ids) {
        if (through != null && id > through) break // Pending IDs are in chronological order.
        try {
            if (!process(id)) return false
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onFailure(id, error)
            return false
        }
    }
    return true
}

internal fun shouldRetryAmbientTranscription(attempt: Int, previouslyCapped: Boolean): Boolean =
    attempt < 3 && !previouslyCapped

private fun JSONObject.withSpeech(samples: Int, speech: SpeechSegment?) = apply {
    if (speech != null && speech.start >= 0 && speech.end > speech.start && speech.end <= samples) {
        put("speech_bounds", JSONObject().put("samples", samples).put("start", speech.start).put("end", speech.end))
    }
}

private fun JSONObject.savedSpeech(samples: Int): SpeechSegment? {
    val bounds = optJSONObject("speech_bounds") ?: return null
    val start = bounds.optInt("start", -1)
    val end = bounds.optInt("end", -1)
    if (bounds.optInt("samples", -1) != samples || start < 0 || end <= start || end > samples) return null
    return SpeechSegment(start, end)
}

internal class AmbientChunk private constructor(private val folder: File, val id: String) : java.io.Closeable {
    val pcm = File(folder, "$id.pcm")
    private val metadata = AtomicFile(File(folder, "$id.json"))
    private var stream: FileOutputStream? = null
    private var syncedAt = 0L
    private var encodingBuffer = ByteBuffer.allocate(3200).order(ByteOrder.LITTLE_ENDIAN)
    fun append(samples: ShortArray, count: Int, offset: Int = 0) {
        require(offset in 0..samples.size && count in 0..samples.size - offset)
        if (count == 0) return
        if (encodingBuffer.capacity() < count * 2)
            encodingBuffer = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        val bytes = encodingBuffer
        bytes.clear()
        repeat(count) { bytes.putShort(samples[offset + it]) }
        val output = stream ?: FileOutputStream(pcm, true).also { stream = it }
        output.write(bytes.array(), 0, count * 2)
        if (System.currentTimeMillis() - syncedAt >= 1000) { output.fd.sync(); syncedAt = System.currentTimeMillis() }
    }

    fun seal(samples: Int, speech: SpeechSegment?, continuation: Boolean) {
        // Never publish cached bounds before the corresponding PCM is durable.
        closeStream()
        val json = JSONObject(String(metadata.readFully(), Charsets.UTF_8))
            .put("continuation", continuation).withSpeech(samples, speech)
        val output = metadata.startWrite()
        try { output.write(json.toString().toByteArray()); metadata.finishWrite(output) }
        catch (error: Throwable) { metadata.failWrite(output); throw error }
    }

    private fun closeStream() {
        val output = stream ?: return
        stream = null
        output.use { it.fd.sync() }
    }

    override fun close() {
        try { closeStream() }
        finally { active.remove(id) }
    }
    private fun quarantine(error: InvalidAmbientChunk) {
        val marker = AtomicFile(File(folder, "$id.failed"))
        val output = marker.startWrite()
        val diagnostic = JSONObject().put("reason", "invalid-chunk")
            .put("error", error.cause?.javaClass?.simpleName).put("failed_at", System.currentTimeMillis())
        try { output.write(diagnostic.toString().toByteArray()); marker.finishWrite(output) }
        catch (error: Throwable) { marker.failWrite(output); throw error }
        android.util.Log.w("AmbientTranscription", "Invalid chunk $id isolated; original files retained", error)
    }
    private fun finish() {
        if (pcm.exists()) check(pcm.delete())
        metadata.delete()
    }
    companion object {
        const val MAX_DURATION_MILLIS = 60_000L
        const val MAX_SAMPLES = 16_000 * 60
        private val active = ConcurrentHashMap.newKeySet<String>()
        private val processing = Mutex()
        private fun directory(context: Context) = com.locusable.admh.data.AppStorage.directory(context, "recordings/ambient").apply { mkdirs() }
        fun pending(context: Context): List<String> = directory(context).listFiles().orEmpty()
            .filter { it.extension == "json" && it.nameWithoutExtension !in active && !File(it.parentFile, "${it.nameWithoutExtension}.failed").exists() }.map { it.nameWithoutExtension }.sorted()
        fun pendingBytes(context: Context): Long {
            val folder = directory(context)
            return folder.listFiles().orEmpty().filter { file ->
                !file.name.contains(".failed") &&
                    !File(folder, "${file.name.substringBefore('.')}.failed").exists()
            }.sumOf { it.length() }
        }

        private fun checkedTail(state: JSONObject, session: String): JSONObject = chunkData {
            require(session.isNotBlank() && state.getString("session") == session)
            if (state.has("pcm")) {
                val pcm = android.util.Base64.decode(state.getString("pcm"), android.util.Base64.NO_WRAP)
                require(pcm.size <= MAX_SAMPLES * 2 && pcm.size % 2 == 0)
                require(state.getLong("started_at") >= 0)
                require(state.getInt("skip_samples") in 0..pcm.size / 2)
            }
            state
        }

        private fun tailName(session: String) = "aligned-${UUID.nameUUIDFromBytes(session.toByteArray())}.state"

        // A missing/corrupt chunk is a timeline gap: never join the old tail across it.
        // Keep the tail's original PCM in an archive before replacing its state.
        private fun readTail(folder: File, id: String, session: String, tailFile: AtomicFile): JSONObject {
            if (!tailFile.baseFile.exists()) return JSONObject()
            val bytes = tailFile.readFully() // IO failures must remain retryable.
            val tail = try {
                checkedTail(chunkData { JSONObject(String(bytes)) }, session)
            } catch (_: InvalidAmbientChunk) { null }
            val gap = tail?.has("pcm") == true && folder.listFiles().orEmpty().any { file ->
                if (file.extension != "failed") false
                else {
                    val failedId = file.nameWithoutExtension
                    val after = tail.optString("through", "${tail.getLong("started_at")}-")
                    failedId > after && failedId < id && runCatching {
                        JSONObject(String(AtomicFile(File(folder, "$failedId.json")).readFully()))
                            .getString("session") == session
                    }.getOrDefault(true)
                }
            }
            if (tail != null && !gap) return tail
            val archive = AtomicFile(File(folder, "$id.failed-tail"))
            val output = archive.startWrite()
            try { output.write(bytes); archive.finishWrite(output) }
            catch (error: Throwable) { archive.failWrite(output); throw error }
            return JSONObject()
        }
        suspend fun transcriptionCutoff(context: Context, cutoff: Long): Long = processing.withLock {
            val folder = directory(context)
            val files = folder.listFiles() ?: return@withLock 0L
            val chunkStarts = active.asSequence().plus(files.asSequence()
                // Active writers already participate above. An uncommitted first write has no queue item.
                .filter { it.extension == "json" || it.name.endsWith(".json.bak") ||
                    (it.name.endsWith(".json.new") && File(folder, it.name.removeSuffix(".json.new") + ".pcm").exists()) }
                .map { it.name.substringBefore(".json") }
                .filter { !File(folder, "$it.failed").exists() })
                .mapNotNull { it.substringBefore('-').toLongOrNull() }
            val tailStarts = files.asSequence().filter { it.name.startsWith("aligned-") && it.extension == "state" }
                .map { file ->
                    try {
                        val bytes = AtomicFile(file).readFully()
                        chunkData {
                            val state = JSONObject(String(bytes))
                            require(file.name == tailName(state.getString("session")))
                            if (state.has("pcm")) state.getLong("started_at").also { require(it >= 0) } else cutoff
                        }
                    } catch (_: InvalidAmbientChunk) {
                        isolate(file)
                        cutoff
                    } catch (_: IOException) {
                        // Unknown I/O errors are retryable. Never skip audio that may still be readable.
                        0L
                    }
                }
            (chunkStarts + tailStarts).fold(cutoff) { boundary, startedAt -> minOf(boundary, startedAt) }
        }
        fun create(context: Context, session: String, startedAt: Long): AmbientChunk {
            val chunk = AmbientChunk(directory(context), "$startedAt-${UUID.randomUUID()}")
            active.add(chunk.id)
            val file = try { chunk.metadata.startWrite() } catch (error: Throwable) {
                active.remove(chunk.id)
                throw error
            }
            try {
                file.write(JSONObject().put("session", session).put("started_at", startedAt)
                    .put("retain_audio",com.locusable.admh.data.settings.AssistantPreferences.load(context).retainAudio)
                    .toString().toByteArray())
                chunk.metadata.finishWrite(file)
            } catch (error: Throwable) { active.remove(chunk.id); chunk.metadata.failWrite(file); throw error }
            return chunk
        }
        // Startup runs before capture resumes. Serialize with any transcription worker restored by Android.
        suspend fun finishInterruptedSessions(context: Context) = processing.withLock {
            val folder = directory(context)
            val sessions = linkedSetOf<String>()
            val files = folder.listFiles() ?: throw IOException("Cannot list recordings")
            for (file in files) {
                if (!file.name.endsWith(".json.new") && !file.name.endsWith(".json.bak") &&
                    !(file.name.startsWith("aligned-") && file.name.endsWith(".state.bak"))) continue
                val base = File(folder, file.nameWithoutExtension)
                val id = base.nameWithoutExtension
                if (id in active || File(folder, "$id.failed").exists()) continue
                if (file.extension == "bak") {
                    // AtomicFile restores a legacy backup even when the base file is missing.
                    if (file.exists()) AtomicFile(base).openRead().close()
                } else if (!base.exists() && !File(folder, "$id.json.bak").exists() && file.exists()) {
                    // No audio can be appended until create() commits the initial metadata.
                    // Preserve unexpected audio and let normal validation handle its metadata.
                    if (File(folder, "$id.pcm").exists()) {
                        if (!file.renameTo(base)) throw IOException("Cannot restore recording metadata")
                    } else isolate(file)
                }
            }
            for (file in folder.listFiles() ?: throw IOException("Cannot list recordings")) {
                val tail = file.name.startsWith("aligned-") && file.extension == "state"
                if (!tail && (file.extension != "json" || file.nameWithoutExtension in active ||
                        File(folder, "${file.nameWithoutExtension}.failed").exists())) continue
                try {
                    val bytes = AtomicFile(file).readFully()
                    val meta = chunkData { JSONObject(String(bytes)) }
                    val session = chunkData { meta.getString("session").also { require(it.isNotBlank()) } }
                    if (tail) {
                        chunkData { require(file.name == tailName(session)) }
                        checkedTail(meta, session)
                    }
                    sessions.add(session)
                } catch (_: InvalidAmbientChunk) {
                    // Bad chunk metadata is quarantined by processAligned. A lone tail has no such worker.
                    if (tail) isolate(file)
                } catch (error: IOException) {
                    android.util.Log.w("AmbientTranscription", "Recording state unavailable, retained for retry", error)
                }
            }
            sessions.forEach { session ->
                val end = create(context, session, System.currentTimeMillis())
                end.close()
            }
        }
        private fun isolate(file: File) {
            val archive = File(file.parentFile, "${file.name}.${UUID.randomUUID()}.failed-state")
            if (!file.renameTo(archive)) throw IOException("Cannot isolate interrupted recording state")
            android.util.Log.w("AmbientTranscription", "Isolated invalid recording state, original bytes retained")
        }

        fun enqueue(context: Context, id: String) {
            WorkQueue.enqueue<AmbientTranscriptionWorker>(context, "ambient-$id", data = workDataOf("chunk" to id))
        }

        fun enqueueTranscription(context: Context) {
            WorkQueue.enqueue<AmbientTranscriptionWorker>(
                context, "ambient-transcription-recovery", ExistingWorkPolicy.APPEND_OR_REPLACE,
                data = workDataOf("recover" to true),
            )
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
            return processing.withLock {
                if (id in active) return@withLock false
                if (!chunk.metadata.baseFile.exists() || File(chunk.folder,"$id.failed").exists()) return@withLock true
                try {
                    val metadataBytes = chunk.metadata.readFully()
                    val meta = chunkData {
                        JSONObject(String(metadataBytes)).also {
                            require(it.getString("session").isNotBlank() && it.getLong("started_at") >= 0)
                            require(!it.has("aligned_prepared") || it.get("aligned_prepared") is JSONObject)
                        }
                    }
                    val session=meta.getString("session")
                    if (pending(context).any { earlier -> earlier<id && runCatching {
                        JSONObject(String(AtomicFile(File(directory(context),"$earlier.json")).readFully())).optString("session")==session
                    }.getOrDefault(true) }) return@withLock false
                    val tailFile=AtomicFile(File(chunk.folder, tailName(session)))
                    var prepared=meta.optJSONObject("aligned_prepared")
                    if (prepared==null) {
                        chunkData { require(chunk.pcm.length() <= MAX_SAMPLES * 2 && chunk.pcm.length() % 2 == 0L) }
                        val bytes=if(chunk.pcm.exists()) chunk.pcm.readBytes() else ByteArray(0)
                        chunkData { require(bytes.size <= MAX_SAMPLES * 2 && bytes.size % 2 == 0) }
                        val tail=readTail(chunk.folder, id, session, tailFile)
                        val prefix=if(tail.has("pcm")) android.util.Base64.decode(tail.getString("pcm"),android.util.Base64.NO_WRAP) else ByteArray(0)
                        check(prefix.size<=MAX_SAMPLES*2 && prefix.size%2==0)
                        val input=ByteBuffer.wrap(prefix+bytes).order(ByteOrder.LITTLE_ENDIAN)
                        val samples=FloatArray(input.remaining()/2) { input.short/32768f }
                        val started=if(prefix.isNotEmpty()) tail.getLong("started_at") else meta.getLong("started_at")
                        val voice = when {
                            samples.isEmpty() -> null
                            prefix.isEmpty() -> meta.savedSpeech(samples.size) ?: segment(samples)
                            bytes.isEmpty() -> tail.savedSpeech(samples.size) ?: segment(samples)
                            else -> {
                                val detected = segment(samples)
                                // A short, known tail can fall below the VAD minimum once split off.
                                // Preserve it even if the join detects only later speech or none at all.
                                val retained = tail.savedSpeech(prefix.size / 2)
                                when {
                                    retained == null -> detected
                                    detected == null -> retained
                                    else -> SpeechSegment(minOf(detected.start, retained.start), maxOf(detected.end, retained.end))
                                }
                            }
                        }
                        val rows=org.json.JSONArray()
                        var nextTail=JSONObject().put("session",session).put("through", id)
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
                                val sentences = if (result.aligned) turnSentences(window.committed, speakers)
                                    else timedSentences(window.committed)
                                sentences.forEach { part ->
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
                                    .withSpeech(samples.size - retainFrom,
                                        SpeechSegment((voice.start - retainFrom).coerceAtLeast(0), voice.end - retainFrom))
                            }
                        }
                        val speakerPcm = if (enabledSince >= 0) {
                            val speakerBytes = ByteBuffer.allocate(audio.size * 2).order(ByteOrder.LITTLE_ENDIAN)
                            audio.forEach { speakerBytes.putShort((it * 32768f).toInt().coerceIn(-32768, 32767).toShort()) }
                            android.util.Base64.encodeToString(speakerBytes.array(), android.util.Base64.NO_WRAP)
                        } else "" // Older readers require the field even when recognition is disabled.
                        prepared=JSONObject().put("rows",rows).put("tail",nextTail).put("audio_start",audioStart)
                            .put("enabled_since",enabledSince).put("speaker_pcm",speakerPcm)
                        meta.put("aligned_prepared",prepared)
                        val out=chunk.metadata.startWrite()
                        try { out.write(meta.toString().toByteArray()); chunk.metadata.finishWrite(out) }
                        catch(error: Throwable) { chunk.metadata.failWrite(out); throw error }
                    }
                    val rowJson=chunkData { prepared.getJSONArray("rows") }
                    val preparedEnabledSince = chunkData { prepared.getLong("enabled_since") }
                    val speakerBytes = if (preparedEnabledSince >= 0) chunkData {
                        android.util.Base64.decode(prepared.getString("speaker_pcm"), android.util.Base64.NO_WRAP).also {
                            require(it.size <= MAX_SAMPLES * 4 && it.size % 2 == 0)
                        }
                    } else null
                    val preparedAudioStart = chunkData { prepared.getLong("audio_start").also { require(it >= 0) } }
                    val next = chunkData {
                        checkedTail(prepared.getJSONObject("tail"), session)
                    }
                    val recognitionStillEnabled = preparedEnabledSince >= 0 && preparedEnabledSince ==
                        com.locusable.admh.data.settings.SpeakerRecognitionPreferences.enabledSince(context)
                    val rows=chunkData {
                        (0 until rowJson.length()).map { index ->
                            val row=rowJson.getJSONObject(index)
                            MemorySegment(row.getString("id"),session,row.getLong("started_at"),row.getLong("ended_at"),row.getString("text"),
                                if (recognitionStillEnabled) SpeakerMatch.from(row.optJSONObject("speaker")) else SpeakerMatch(),
                                audioTags = AudioTags.fromJson(row.optJSONObject("audio_tags")))
                        }.filter { hasTranscriptContent(it.text) }
                    }
                    MemoryStore.saveSegments(context, rows)
                    if (speakerBytes != null) {
                        val buffer = ByteBuffer.wrap(speakerBytes).order(ByteOrder.LITTLE_ENDIAN)
                        enqueueSpeakers(id, FloatArray(speakerBytes.size / 2) { buffer.short / 32768f },
                            preparedAudioStart, session, preparedEnabledSince, rows.filter { it.speaker.status == "disabled" })
                    }
                    val out=tailFile.startWrite()
                    try { out.write(next.toString().toByteArray()); tailFile.finishWrite(out) }
                    catch(error: Throwable) { tailFile.failWrite(out); throw error }
                    if (chunk.pcm.exists() && meta.optBoolean("retain_audio") &&
                        com.locusable.admh.data.settings.AssistantPreferences.load(context).retainAudio) {
                        val target = com.locusable.admh.data.AppStorage.directory(context,"recordings/retained")
                        val archive = AtomicFile(File(target,chunk.pcm.name))
                        val stream = archive.startWrite()
                        try {
                            chunk.pcm.inputStream().use { it.copyTo(stream) }
                            archive.finishWrite(stream)
                        } catch (error: Throwable) {
                            archive.failWrite(stream)
                            throw error
                        }
                    }
                    chunk.finish()
                    if(!next.has("pcm")) tailFile.delete()
                    true
                } catch (error: InvalidAmbientChunk) {
                    chunk.quarantine(error)
                    true
                }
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
                // Each new chunk also gives older, retained chunks another chance to finish.
                drainAmbientChunks(AmbientChunk.pending(applicationContext),
                    through = if (recovering) null else id,
                    process = { chunk -> AmbientChunk.processAligned(applicationContext, chunk) },
                    onFailure = { chunk, error ->
                        android.util.Log.w("AmbientTranscription", "Failed to transcribe $chunk; recording retained", error)
                    },
                )
            }
            if (done) {
                val waiting = com.locusable.admh.data.session.SessionStore.read(applicationContext) {
                    com.locusable.admh.data.memory.JournalWork.waitingForAudio(it)
                }
                if (waiting) com.locusable.admh.application.memory.MemoryProcessingWorker.recover(applicationContext)
                Result.success()
            } else retryTranscription()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { retryTranscription() }
        catch (e: LinkageError) { android.util.Log.w("AmbientTranscription", "chunk=$id retry", e); retryTranscription() }
    }
    private fun retryTranscription(): Result {
        if (shouldRetryAmbientTranscription(runAttemptCount, inputData.getBoolean("cappedRetry", false))) return Result.retry()
        // A new recording/recovery request may retry later. Do not create an immortal work chain,
        // and do not label normal recordings as corrupt when a shared model/IO service is down.
        android.util.Log.w("AmbientTranscription", "Retry limit reached; pending recordings retained for recovery")
        return Result.success()
    }
}
