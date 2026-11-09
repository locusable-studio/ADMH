package com.locusable.cuip.speech

import kotlin.math.sqrt

internal data class SpeechSegment(val start: Int, val end: Int)

internal class SpeechSegmenter(private val initialSilenceSamples: Int = 80_000) {
    private var processed = 0
    private var firstVoice = -1
    private var lastVoiceEnd = 0
    private var voicedSamples = 0
    private var finished = false

    val shouldFinishRecording: Boolean
        get() = if (lastVoiceEnd > 0) processed - lastVoiceEnd >= 48_000 else processed >= initialSilenceSamples

    fun accept(samples: FloatArray, available: Int) {
        require(available <= samples.size && available >= processed)
        while (processed + 320 <= available) {
            var energy = 0.0
            for (i in processed until processed + 320) energy += samples[i] * samples[i]
            if (sqrt(energy / 320) >= 0.0035) {
                if (firstVoice < 0) firstVoice = maxOf(0, processed - 3200)
                lastVoiceEnd = processed + 320
                voicedSamples += 320
            }
            processed += 320
        }
    }

    fun finish(available: Int): SpeechSegment? {
        if (finished || voicedSamples < 3200) return null
        finished = true
        return SpeechSegment(firstVoice, minOf(available, lastVoiceEnd + 2400))
    }
}
