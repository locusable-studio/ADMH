package com.locusable.admh.speaker

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import com.locusable.admh.domain.memory.MemoryTranscriptQuality
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class SpeakerSpan(val start: Int, val end: Int, val match: SpeakerMatch)

internal class SpeakerProfilesUnavailable : IllegalStateException("Speaker registration required")

internal object SpeakerEngine {
    private const val WINDOW_SAMPLES = 10 * 16_000
    private val lock = Mutex()
    private val enrollmentRunner = SpeakerCheckRunner()
    private var extractor: SpeakerEmbeddingExtractor? = null
    private var diarizer: OfflineSpeakerDiarization? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var releaseJob: Job? = null
    private var keepWarm = false

    suspend fun setWarm(context: Context, enabled: Boolean) = withContext(Dispatchers.Default) {
        lock.withLock {
            keepWarm = enabled
            releaseJob?.cancel()
            try {
                if (enabled) {
                    loadDiarizer(context)
                    loadExtractor(context)
                }
            } catch (error: Exception) {
                releaseModels()
                throw error
            } catch (error: LinkageError) {
                releaseModels()
                throw error
            } finally { scheduleRelease() }
        }
    }

    fun releaseForMemoryPressure() {
        scope.launch { lock.withLock {
            releaseJob?.cancel()
            releaseModels()
        } }
    }

    private fun releaseModels() {
        val oldDiarizer = diarizer
        val oldExtractor = extractor
        diarizer = null
        extractor = null
        try { oldDiarizer?.release() }
        finally { oldExtractor?.release() }
    }

    private fun scheduleRelease() {
        releaseJob?.cancel()
        if (keepWarm) return
        releaseJob = scope.launch {
            delay(120_000)
            lock.withLock { releaseModels() }
        }
    }

    private fun loadExtractor(context: Context): SpeakerEmbeddingExtractor =
        extractor ?: SpeakerEmbeddingExtractor(config = embeddingConfig(context)).also { extractor = it }
    private fun embeddingConfig(context: Context) = SpeakerEmbeddingExtractorConfig(
        model = SpeakerModelStore.get(context).model.absolutePath, numThreads = 2, provider = "cpu")
    private fun extract(context: Context, samples: FloatArray): FloatArray? {
        if (samples.size < 4_000 || !MemoryTranscriptQuality.audible(samples, 0, samples.size)) return null
        val engine = loadExtractor(context)
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            stream.inputFinished()
            if (engine.isReady(stream)) SpeakerMath.normalize(engine.compute(stream)) else null
        } finally { stream.release() }
    }
    private fun loadDiarizer(context: Context): OfflineSpeakerDiarization =
        diarizer ?: OfflineSpeakerDiarization(config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = SpeakerModelStore.get(context).segmentation.absolutePath), numThreads = 2),
            embedding = embeddingConfig(context), clustering = FastClusteringConfig(numClusters = -1, threshold = 0.5f),
            minDurationOn = 0.2f, minDurationOff = 0.3f)).also { diarizer = it }
    private fun turns(context: Context, samples: FloatArray): Array<OfflineSpeakerDiarizationSegment> =
        loadDiarizer(context).process(samples).sortedBy { it.start }.toTypedArray()
    suspend fun splitForTranscription(context: Context, samples: FloatArray): List<SpeakerInterval> = withContext(Dispatchers.IO) {
        lock.withLock {
            releaseJob?.cancel()
            try {
                val ready = SpeakerModelStore.get(context).state.value == SpeakerModelState.Ready
                buildList {
                    for (start in samples.indices step WINDOW_SAMPLES) {
                        currentCoroutineContext().ensureActive()
                        val end = minOf(start + WINDOW_SAMPLES, samples.size)
                        val turns = if (ready) turns(context, samples.copyOfRange(start, end))
                            .map { SpeakerTurn(it.start, it.end, it.speaker) } else emptyList()
                        val intervals = transcriptionIntervals(speakerIntervals(turns, end - start), turns)
                        addAll(intervals.map { it.copy(start = it.start + start, end = it.end + start) })
                    }
                }
            } finally { scheduleRelease() }
        }
    }

    suspend fun identify(context: Context, samples: FloatArray): List<SpeakerSpan> {
        val profiles = SpeakerStore.list(context).filter { SpeakerMath.normalize(it.embedding) != null }
        if (profiles.isEmpty()) throw SpeakerProfilesUnavailable()
        check(SpeakerModelStore.get(context).state.value == SpeakerModelState.Ready) { "Speaker models are not ready" }
        if (samples.size > WINDOW_SAMPLES) {
            val result = mutableListOf<SpeakerSpan>()
            var offset = 0
            while (offset < samples.size) {
                currentCoroutineContext().ensureActive()
                val end = minOf(samples.size, offset + WINDOW_SAMPLES)
                result += identify(context, samples.copyOfRange(offset, end)).map { it.copy(start = it.start + offset, end = it.end + offset) }
                offset = end
            }
            return result
        }
        return withContext(Dispatchers.IO) { lock.withLock {
            releaseJob?.cancel()
            try {
                val started = android.os.SystemClock.elapsedRealtime()
                val raw = turns(context, samples)
                val separated = android.os.SystemClock.elapsedRealtime()

                if (raw.isEmpty()) return@withLock listOf(SpeakerSpan(0, samples.size, SpeakerMatch(status = "unidentified")))
                val turns = raw.map { SpeakerTurn(it.start,it.end,it.speaker) }
                val merged = speakerIntervals(turns, samples.size)
                val matches = speakerSamples(samples, merged).mapValues { (speaker, audio) ->
                    val vector = meanSpeakerEmbedding(recognitionWindows(audio).mapNotNull {
                        currentCoroutineContext().ensureActive()
                        extract(context, it)
                    })
                    val match = SpeakerMath.match(vector, profiles)
                    val scores = if (vector == null) emptyList() else profiles.map {
                        SpeakerMath.cosine(vector, it.embedding)
                    }.sortedDescending()
                    android.util.Log.i("SpeakerIdentify",
                        "cluster=$speaker audioMs=${audio.size / 16} vector=${vector != null} status=${match.status} best=${scores.firstOrNull()} second=${scores.getOrNull(1)}")
                    match
                }

                android.util.Log.i("SpeakerIdentify",
                    "audioMs=${samples.size / 16} separationMs=${separated - started} matchingMs=${android.os.SystemClock.elapsedRealtime() - separated} speakers=${matches.size} matched=${matches.values.count { it.status == "matched" }}")
                transcriptionIntervals(merged, turns).map { (start, end, speaker) ->

                    val match = if (speaker == null) SpeakerMatch(status = "unidentified")
                        else matches.getValue(speaker)
                    SpeakerSpan(start, end, match)
                }
            } catch (e: CancellationException) { throw e }
            catch (error: Exception) {
                android.util.Log.w("SpeakerIdentify", "Inference failed; resetting models for retry", error)
                try { releaseModels() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
                throw error
            }
            catch (error: LinkageError) {
                android.util.Log.w("SpeakerIdentify", "Native inference failed; resetting models for retry", error)
                try { releaseModels() } catch (cleanup: Exception) { error.addSuppressed(cleanup) }
                catch (cleanup: LinkageError) { error.addSuppressed(cleanup) }
                throw error
            }
            finally { scheduleRelease() }
        } }
    }
    suspend fun enroll(context: Context, samples: FloatArray): FloatArray =
        enrollmentRunner.run {
            val started = android.os.SystemClock.elapsedRealtime()
            var stage = "speech"
            try {
                check(SpeakerModelStore.get(context).state.value == SpeakerModelState.Ready) {
                    com.locusable.admh.appText(com.locusable.admh.R.string.speaker_model_required)
                }
                val vad = Vad(context.assets, VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(model = "silero_vad.onnx", windowSize = 512),
                    sampleRate = 16000, numThreads = 1, provider = "cpu"))
                val parts = mutableListOf<FloatArray>()
                try {
                    var offset = 0
                    while (offset < samples.size) {
                        currentCoroutineContext().ensureActive()
                        val end = minOf(offset + 512, samples.size)
                        val frame = FloatArray(512)
                        samples.copyInto(frame, 0, offset, end)
                        vad.acceptWaveform(frame)
                        while (!vad.empty()) { parts.add(vad.front().samples); vad.pop() }
                        offset = end
                    }
                    vad.flush()
                    while (!vad.empty()) { parts.add(vad.front().samples); vad.pop() }
                } finally { vad.release() }
                val speech = FloatArray(parts.sumOf { it.size })
                var offset = 0
                parts.forEach { it.copyInto(speech, offset); offset += it.size }
                val windows = enrollmentWindows(speech)
                check(windows.isNotEmpty()) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_too_short) }
                currentCoroutineContext().ensureActive()
                stage = "loading"
                val engine = SpeakerEmbeddingExtractor(config = embeddingConfig(context).copy(numThreads = 2))
                val vectors = try {
                    windows.mapIndexed { index, audio ->
                        currentCoroutineContext().ensureActive()
                        stage = "embedding_${index + 1}"
                        val stream = engine.createStream()
                        try {
                            stream.acceptWaveform(audio, 16000)
                            stream.inputFinished()
                            check(engine.isReady(stream)) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_too_short) }
                            engine.compute(stream)
                        } finally { stream.release() }
                    }
                } finally { engine.release() }
                currentCoroutineContext().ensureActive()
                stage = "matching"
                checkNotNull(consistentEnrollment(vectors)) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_inconsistent) }
            } catch (error: Exception) {
                android.util.Log.w("SpeakerEnrollment", "Check failed at $stage: ${error.javaClass.simpleName}")
                throw error
            } finally {
                android.util.Log.i("SpeakerEnrollment", "Check ended at $stage after ${android.os.SystemClock.elapsedRealtime() - started}ms")
            }
        }
}
