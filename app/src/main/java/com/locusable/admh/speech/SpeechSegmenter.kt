package com.locusable.admh.speech

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

internal data class SpeechSegment(val start: Int, val end: Int)

internal class SpeechSegmenter(
    private val probability: (FloatArray) -> Float,
    private val initialSilenceSamples: Int = 80_000,
    private val release: () -> Unit = {},
    private val resetModel: () -> Unit = {},
) : java.io.Closeable {
    private val window = FloatArray(512)
    private var processed = 0
    private var availableSamples = 0
    private var firstVoice = -1
    private var lastVoiceEnd = 0
    private var speechRun = 0
    private var active = false
    private var confirmed = false
    private var finished = false
    private var closed = false

    val speechStart: Int? get() = firstVoice.takeIf { it >= 0 }

    val shouldFinishRecording: Boolean
        get() = !active && if (lastVoiceEnd > 0) availableSamples - lastVoiceEnd >= 19_200
            else availableSamples >= initialSilenceSamples

    fun accept(samples: FloatArray, available: Int) {
        check(!closed && !finished)
        require(available <= samples.size && available >= availableSamples)
        availableSamples = available
        while (processed + 512 <= available) {
            samples.copyInto(window, 0, processed, processed + window.size)
            val score = probability(window)
            active = score >= if (confirmed) 0.35f else 0.5f
            if (!active) confirmed = false
            speechRun = if (active) speechRun + 512 else 0
            if (speechRun >= 2560) {
                confirmed = true
                if (firstVoice < 0) firstVoice = maxOf(0, processed + 512 - speechRun - 3200)
                lastVoiceEnd = processed + 512
            }
            processed += 512
        }
    }

    fun finish(available: Int): SpeechSegment? {
        if (finished) return null
        finished = true
        return if (firstVoice < 0) null else SpeechSegment(firstVoice, minOf(available, lastVoiceEnd + 3200))
    }

    /** Starts another independent window without recreating the native model. */
    fun reset() {
        check(!closed)
        resetModel()
        processed = 0
        availableSamples = 0
        firstVoice = -1
        lastVoiceEnd = 0
        speechRun = 0
        active = false
        confirmed = false
        finished = false
    }

    override fun close() {
        if (!closed) {
            closed = true
            release()
        }
    }

    companion object {
        fun create(context: Context, initialSilenceSamples: Int = 80_000): SpeechSegmenter {
            val vad = Vad(context.assets, VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(model = "silero_vad.onnx", windowSize = 512),
                sampleRate = 16_000, numThreads = 1, provider = "cpu"))
            return SpeechSegmenter(vad::compute, initialSilenceSamples, vad::release, vad::reset)
        }
    }
}
