package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryTextSegments
import com.locusable.admh.domain.memory.MemoryTranscriptQuality
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.data.memory.MemoryStore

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
    private fun delete() {
        check(!pcm.exists() || pcm.delete())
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
        fun pendingBytes(context: Context): Long = directory(context).listFiles().orEmpty().sumOf { it.length() }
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

            AmbientTranscription.kick(context)
            WorkManager.getInstance(context).enqueueUniqueWork("ambient-$id", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AmbientTranscriptionWorker>().setInputData(workDataOf("chunk" to id)).build())
        }
        suspend fun processAligned(context: Context, id: String,
            recognize: suspend (FloatArray) -> TimedTranscript = { SenseVoiceEngine.transcribeTimed(SpeechModelStore.get(context),it) },
            segment: (FloatArray) -> SpeechSegment? = { samples -> SpeechSegmenter.create(context).use { it.accept(samples,samples.size); it.finish(samples.size) } },
            enqueueSpeakers: suspend (String,FloatArray,Long,String,Long,List<MemorySegment>) -> Unit = { key,audio,start,session,enabled,rows ->
                MemorySpeakerJobs.enqueue(context,key,audio,start,session,enabled,rows)
            },
        ): Boolean {
            require(id.matches(Regex("[0-9]+-[a-fA-F0-9-]{36}")))
            val chunk=AmbientChunk(directory(context),id)
            val existing = if (chunk.metadata.baseFile.exists()) try { JSONObject(String(chunk.metadata.readFully())) }
                catch (_: org.json.JSONException) { chunk.quarantine(); return true } else null
            if (existing != null && (existing.optString("session").isBlank() || existing.optLong("started_at",-1)<0)) {
                chunk.quarantine(); return true
            }
            val legacyTail = existing?.optString("session")?.takeIf { it.isNotBlank() }?.let {
                File(directory(context),"tail-${UUID.nameUUIDFromBytes(it.toByteArray())}.state")
            }
            if (existing?.has("prepared") == true || legacyTail?.exists() == true)
                return process(context,id,{ recognize(it).text },segment)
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
                        val result=recognize(audio)
                        val skip=(tail.optInt("skip_samples")-voice.start).coerceAtLeast(0)
                        val window=transcriptWindow(result,audio.size,meta.optBoolean("continuation"),skip)
                        android.util.Log.i("AudioPipeline","audioMs=${audio.size/16} aligned=${result.aligned} parts=${result.parts.size} retained=${window.retainedFrom!=null}")
                        timedSentences(window.committed).forEach { part ->
                            val index=rows.length()
                            rows.put(MemorySegment(if(index==0) id else "$id:$index",session,
                                audioStart+part.start/16,audioStart+part.end/16,part.text,SpeakerMatch()).json())
                        }
                        window.retainedFrom?.let { from ->
                            val retainFrom=(voice.start+from-1600).coerceAtLeast(0)
                            val buffer=ByteBuffer.allocate((samples.size-retainFrom)*2).order(ByteOrder.LITTLE_ENDIAN)
                            for(i in retainFrom until samples.size) buffer.putShort((samples[i]*32768f).toInt().coerceIn(-32768,32767).toShort())
                            nextTail=nextTail.put("started_at",started+retainFrom/16)
                                .put("skip_samples",voice.start+from-retainFrom)
                                .put("pcm",android.util.Base64.encodeToString(buffer.array(),android.util.Base64.NO_WRAP))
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
                val rows=(0 until rowJson.length()).map { index ->
                    val row=rowJson.getJSONObject(index)
                    MemorySegment(row.getString("id"),session,row.getLong("started_at"),row.getLong("ended_at"),row.getString("text"))
                }.filter { hasTranscriptContent(it.text) }
                MemoryStore.saveSegments(context,rows)
                val speakerBytes=android.util.Base64.decode(prepared.getString("speaker_pcm"),android.util.Base64.NO_WRAP)
                val buffer=ByteBuffer.wrap(speakerBytes).order(ByteOrder.LITTLE_ENDIAN)
                enqueueSpeakers(id,FloatArray(speakerBytes.size/2) { buffer.short/32768f },
                    prepared.getLong("audio_start"),session,prepared.getLong("enabled_since"),rows)
                val next=prepared.getJSONObject("tail")
                val out=tailFile.startWrite()
                try { out.write(next.toString().toByteArray()); tailFile.finishWrite(out) }
                catch(error: Throwable) { tailFile.failWrite(out); throw error }
                chunk.delete()
                if(!next.has("pcm")) tailFile.delete()
                true
            }
        }

        suspend fun process(context: Context, id: String,
            recognize: suspend (FloatArray) -> String,
            segment: (FloatArray) -> SpeechSegment? = { samples -> SpeechSegmenter.create(context).use { it.accept(samples, samples.size); it.finish(samples.size) } },
            identify: suspend (FloatArray) -> List<SpeakerSpan> = { SpeakerEngine.identify(context, it) },
        ): Boolean = processing.withLock {
            require(id.matches(Regex("[0-9]+-[a-fA-F0-9-]{36}")))
            if (id in active) return@withLock false
            val chunk = AmbientChunk(directory(context), id)
            if (!chunk.metadata.baseFile.exists()) return@withLock true
            if (File(chunk.folder, "$id.failed").exists()) return@withLock true
            val meta = try { JSONObject(String(chunk.metadata.readFully(), Charsets.UTF_8)) }
                catch (_: org.json.JSONException) { chunk.quarantine(); return@withLock true }
            if (meta.optString("session").isBlank() || !meta.has("started_at") || meta.optLong("started_at", -1) < 0) {
                chunk.quarantine(); return@withLock true
            }
            val session = meta.getString("session")
            val earlierInSession = pending(context).any { earlier ->
                earlier < id && runCatching { JSONObject(String(AtomicFile(File(directory(context), "$earlier.json")).readFully(), Charsets.UTF_8)).optString("session") == session }.getOrDefault(false)
            }
            if (earlierInSession) return@withLock false
            val tailFile = AtomicFile(File(directory(context), "tail-" + UUID.nameUUIDFromBytes(session.toByteArray()) + ".state"))
val tail = if (tailFile.baseFile.exists()) try { JSONObject(String(tailFile.readFully(), Charsets.UTF_8)) }
                catch (_: org.json.JSONException) {
                    check(tailFile.baseFile.renameTo(File(directory(context), "${tailFile.baseFile.name}-${UUID.randomUUID()}.invalid")))
                    JSONObject()
                } else JSONObject()
            var prepared = meta.optJSONObject("prepared")
            if (prepared == null) {
                if (chunk.pcm.length() > MAX_SAMPLES * 2 || chunk.pcm.length() % 2 != 0L) { chunk.quarantine(); return@withLock true }
                val bytes = if (chunk.pcm.exists()) chunk.pcm.readBytes() else ByteArray(0)
                if (bytes.size > MAX_SAMPLES * 2 || bytes.size % 2 != 0) { chunk.quarantine(); return@withLock true }
                val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val samples = FloatArray(bytes.size / 2) { buffer.short / 32768f }
                val voice = (if (samples.isEmpty()) null else segment(samples))?.takeIf {
                    MemoryTranscriptQuality.audible(samples, it.start, it.end)
                }
                val spans = if (voice == null) emptyList() else identifyEnabledAudio(
                    samples.copyOfRange(voice.start, voice.end),
                    meta.getLong("started_at") + voice.start / 16,
                    { com.locusable.admh.data.settings.SpeakerRecognitionPreferences.enabledSince(context) },
                    identify)

                val rows = org.json.JSONArray()
                var pendingText = tail.optString("text")
                var pendingSpeaker = SpeakerMatch.from(tail.optJSONObject("speaker"))
                var pendingStart = tail.optLong("started_at", meta.getLong("started_at"))
                var pendingEnd = tail.optLong("ended_at", pendingStart)
                fun emit(text: String, start: Long, end: Long, speaker: SpeakerMatch) {
                    MemoryTextSegments.split(text).filter(::hasTranscriptContent).forEach { part ->
                        val index = rows.length()
                        rows.put(MemorySegment(if (index == 0) id else "$id:$index", session, start, maxOf(start,end), part, speaker).json())
                    }
                }
spans.forEachIndexed { index, span ->
                    if (pendingText.isNotEmpty() && !SpeakerMath.canJoin(pendingSpeaker,span.match)) {
                        emit(pendingText,pendingStart,pendingEnd,pendingSpeaker)
                        pendingText = ""
                    }
                    val audio = samples.copyOfRange(voice!!.start + span.start, voice.start + span.end)
                    val recognitionStarted = android.os.SystemClock.elapsedRealtime()
                    val text = if (MemoryTranscriptQuality.audible(audio,0,audio.size)) recognize(audio).trim() else ""
                    android.util.Log.i("AmbientTranscription",
                        "audioMs=${audio.size / 16} transcriptionMs=${android.os.SystemClock.elapsedRealtime() - recognitionStarted}")

                    if (!hasTranscriptContent(text)) return@forEachIndexed
                    val start = meta.getLong("started_at") + (voice.start + span.start) / 16
                    val end = meta.getLong("started_at") + (voice.start + span.end) / 16
                    val join = pendingText.isNotEmpty() && SpeakerMath.canJoin(pendingSpeaker,span.match)
                    if (pendingText.isNotEmpty() && !join) emit(pendingText,pendingStart,pendingEnd,pendingSpeaker)
                    val combined = MemoryTextSegments.join(if (join) pendingText else "",text)
                    val combinedStart = if (join) pendingStart else start
                    pendingText = ""
                    val parts = MemoryTextSegments.split(combined).toMutableList()
                    if (meta.optBoolean("continuation") && index == spans.lastIndex && parts.isNotEmpty()) {
                        pendingText = parts.removeAt(parts.lastIndex).trimEnd('。','.')
                        pendingStart = combinedStart
                        pendingEnd = end
                        pendingSpeaker = span.match
                    }
                    parts.forEach { emit(it,combinedStart,end,span.match) }
                }
                if (!meta.optBoolean("continuation") || voice == null) {
                    if (pendingText.isNotEmpty()) emit(pendingText,pendingStart,pendingEnd,pendingSpeaker)
                    pendingText = ""
                }
                prepared = JSONObject().put("rows", rows).put("tail", JSONObject().put("session", session)
                    .put("text",pendingText).put("started_at",pendingStart).put("ended_at",pendingEnd).put("speaker",pendingSpeaker.json()))
                meta.put("prepared", prepared)
                val output = chunk.metadata.startWrite()
                try { output.write(meta.toString().toByteArray()); chunk.metadata.finishWrite(output) }
                catch (error: Throwable) { chunk.metadata.failWrite(output); throw error }
            }
            val savedTail = prepared.optJSONObject("tail")
            if (savedTail == null) { chunk.quarantine(); return@withLock true }
            val readyRows = try {
                val rows = prepared.getJSONArray("rows")
                (0 until rows.length()).map { index ->
                    val row = rows.getJSONObject(index)
                    MemorySegment(row.getString("id"), session, row.getLong("started_at"), row.getLong("ended_at"),
                        row.getString("text"), SpeakerMatch.from(row.optJSONObject("speaker"))).also {
                        require(it.id.isNotBlank() && it.text.isNotBlank() && it.startedAt >= 0 && it.endedAt >= it.startedAt && it.speaker.score.isFinite())
                    }
                }
            } catch (_: org.json.JSONException) { chunk.quarantine(); return@withLock true }
              catch (_: IllegalArgumentException) { chunk.quarantine(); return@withLock true }
            MemoryStore.saveSegments(context, readyRows.filter { hasTranscriptContent(it.text) })
            val output = tailFile.startWrite()
            try { output.write(savedTail.toString().toByteArray()); tailFile.finishWrite(output) }
            catch (error: Throwable) { tailFile.failWrite(output); throw error }
            chunk.delete()
            if (savedTail.optString("text").isEmpty()) tailFile.delete()
            true
        }
    }
}

class AmbientTranscriptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return Result.retry()
        val id = inputData.getString("chunk") ?: return Result.failure()
        return try {
            val model = SpeechModelStore.get(applicationContext)
            if (model.state.value != ModelState.Ready) return Result.retry()
            val done = withContext(Dispatchers.IO) { AmbientTranscription.process(applicationContext, id) }
            if (done) Result.success() else Result.retry()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { Result.retry() }
        catch (_: LinkageError) { Result.retry() }
    }
}
