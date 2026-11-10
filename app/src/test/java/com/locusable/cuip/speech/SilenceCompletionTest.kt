package com.locusable.cuip.speech

import org.junit.Assert.*
import org.junit.Test

class SilenceCompletionTest {
    @Test fun initialSilenceEndsAtFiveSeconds() {
        val detector = SpeechSegmenter(probability = { if (it.any { sample -> sample != 0f }) 1f else 0f })
        val samples = FloatArray(80000)
        detector.accept(samples, 79680)
        assertFalse(detector.shouldFinishRecording)
        detector.accept(samples, 80000)
        assertTrue(detector.shouldFinishRecording)
        assertNull(detector.finish(80000))
    }
    @Test fun speechResetsSilenceTimeout() {
        val detector = SpeechSegmenter(probability = { if (it.any { sample -> sample != 0f }) 1f else 0f })
        val samples = FloatArray(67584)
        for (i in 0 until 16000) samples[i] = 0.02f
        for (i in 24000 until 48000) samples[i] = 0.02f
        detector.accept(samples, 66560)
        assertFalse(detector.shouldFinishRecording)
        detector.accept(samples, 67584)
        assertTrue(detector.shouldFinishRecording)
        assertNotNull(detector.finish(samples.size))
    }
}
