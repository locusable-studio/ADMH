package com.locusable.cuip.speech

import kotlin.math.sqrt

internal data class SpeechSegment(val start: Int, val end: Int)

internal class SpeechSegmenter {
    private var processed = 0
    private var start = -1
    private var lastVoiceEnd = 0
    private var voicedSamples = 0
    private var previousEnd = 0

    val shouldFinishRecording: Boolean
        get() = if (lastVoiceEnd > 0) processed - lastVoiceEnd >= 24_000 else processed >= 40_000

    fun accept(samples: FloatArray, available: Int): List<SpeechSegment> {
        require(available <= samples.size && available >= processed)
        val result = mutableListOf<SpeechSegment>()
        while (processed + FRAME <= available) {
            var energy = 0.0
            for (i in processed until processed + FRAME) energy += samples[i] * samples[i]
            val speech = sqrt(energy / FRAME) >= 0.0035
            if (speech) {
                if (start < 0) start = maxOf(previousEnd, processed - PRE_ROLL)
                lastVoiceEnd = processed + FRAME
                voicedSamples += FRAME
            }
            processed += FRAME
            if (start >= 0 && (processed - lastVoiceEnd >= SILENCE || processed - start >= MAX_SEGMENT)) {
                val end = if (processed - lastVoiceEnd >= SILENCE) minOf(processed, lastVoiceEnd + TAIL) else processed
                if (voicedSamples >= MIN_VOICE) result += SpeechSegment(start, end)
                previousEnd = end
                start = -1
                voicedSamples = 0
            }
        }
        return result
    }

    fun finish(available: Int): SpeechSegment? {
        val segment = if (start >= 0 && voicedSamples >= MIN_VOICE) SpeechSegment(start, available) else null
        start = -1
        voicedSamples = 0
        previousEnd = available
        return segment
    }

    companion object {
        private const val FRAME = 320
        private const val PRE_ROLL = 3_200
        private const val TAIL = 2_400
        private const val SILENCE = 10_400
        private const val MIN_VOICE = 3_200
        private const val MAX_SEGMENT = 192_000
    }
}
