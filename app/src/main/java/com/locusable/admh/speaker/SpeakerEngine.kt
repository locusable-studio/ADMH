package com.locusable.admh.speaker

import android.content.Context
import com.k2fsa.sherpa.onnx.*
import com.locusable.admh.capture.MemoryTranscriptQuality
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class SpeakerSpan(val start: Int, val end: Int, val match: SpeakerMatch)

internal object SpeakerEngine {
    private val lock = Mutex()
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
    suspend fun enroll(context: Context, first: FloatArray, second: FloatArray): FloatArray = withContext(Dispatchers.IO) { lock.withLock {
        check(SpeakerModelStore.get(context).state.value == SpeakerModelState.Ready)
        fun clean(samples: FloatArray): FloatArray {
            val segments = turns(context, samples)
            check(segments.isNotEmpty() && segments.map { it.speaker }.distinct().size == 1) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_inconsistent) }
            val selected = segments.flatMap { part ->
                samples.copyOfRange((part.start * 16000).toInt().coerceIn(0,samples.size), (part.end * 16000).toInt().coerceIn(0,samples.size)).asIterable()
            }.toFloatArray()
            check(selected.size >= 12 * 16000) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_too_short) }
            return selected
        }
        currentCoroutineContext().ensureActive()
        val a = checkNotNull(extract(context, clean(first))) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_too_short) }
        currentCoroutineContext().ensureActive()
        val b = checkNotNull(extract(context, clean(second))) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_too_short) }
        currentCoroutineContext().ensureActive()
        check(SpeakerMath.cosine(a,b) >= SpeakerMath.MATCH) { com.locusable.admh.appText(com.locusable.admh.R.string.speaker_inconsistent) }
        checkNotNull(SpeakerMath.normalize(FloatArray(a.size) { (a[it]+b[it])/2 }))
    } }
}
