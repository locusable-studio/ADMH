package com.locusable.admh.speaker

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import com.locusable.admh.domain.memory.MemoryTranscriptQuality
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class SpeakerSpan(val start: Int, val end: Int, val match: SpeakerMatch)

internal object SpeakerEngine {
    private val lock = Mutex()
    private val enrollmentRunner = SpeakerCheckRunner()
    private var extractor: SpeakerEmbeddingExtractor? = null
    private var diarizer: OfflineSpeakerDiarization? = null
    private fun embeddingConfig(context: Context) = SpeakerEmbeddingExtractorConfig(
        model = SpeakerModelStore.get(context).model.absolutePath, numThreads = 1, provider = "cpu")
    private fun extract(context: Context, samples: FloatArray): FloatArray? {
        if (samples.size < 16_000 * 2 || !MemoryTranscriptQuality.audible(samples, 0, samples.size)) return null
        val engine = extractor ?: SpeakerEmbeddingExtractor(config = embeddingConfig(context)).also { extractor = it }
        val stream = engine.createStream()
        return try {
            stream.acceptWaveform(samples, 16_000)
            stream.inputFinished()
            if (engine.isReady(stream)) SpeakerMath.normalize(engine.compute(stream)) else null
        } finally { stream.release() }
    }
    private fun turns(context: Context, samples: FloatArray): Array<OfflineSpeakerDiarizationSegment> {
        val engine = diarizer ?: OfflineSpeakerDiarization(config = OfflineSpeakerDiarizationConfig(
            segmentation = OfflineSpeakerSegmentationModelConfig(
                pyannote = OfflineSpeakerSegmentationPyannoteModelConfig(model = SpeakerModelStore.get(context).segmentation.absolutePath), numThreads = 1),
            embedding = embeddingConfig(context), clustering = FastClusteringConfig(numClusters = -1, threshold = 0.5f),
            minDurationOn = 0.2f, minDurationOff = 0.3f)).also { diarizer = it }
        return engine.process(samples).sortedBy { it.start }.toTypedArray()
    }
    suspend fun identify(context: Context, samples: FloatArray): List<SpeakerSpan> {
        val profiles = SpeakerStore.list(context)
        if (SpeakerModelStore.get(context).state.value != SpeakerModelState.Ready || profiles.isEmpty())
            return listOf(SpeakerSpan(0, samples.size, SpeakerMatch()))
        if (profiles.none { SpeakerMath.normalize(it.embedding) != null }) return listOf(SpeakerSpan(0,samples.size,SpeakerMatch(status="unidentified")))
        return withContext(Dispatchers.IO) { lock.withLock {
            try {
                val raw = turns(context, samples)
                if (raw.isEmpty()) return@withLock listOf(SpeakerSpan(0, samples.size, SpeakerMatch(status = "unidentified")))
                val merged = speakerIntervals(raw.map { SpeakerTurn(it.start,it.end,it.speaker) }, samples.size)
                merged.map { (start, end, speaker) ->
                    val match = if (speaker == null) SpeakerMatch(status = "unidentified")
                        else SpeakerMath.match(extract(context, samples.copyOfRange(start, end)), profiles)
                    SpeakerSpan(start, end, match)
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { listOf(SpeakerSpan(0, samples.size, SpeakerMatch(status = "unidentified"))) }
            catch (_: LinkageError) { listOf(SpeakerSpan(0, samples.size, SpeakerMatch(status = "unidentified"))) }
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
