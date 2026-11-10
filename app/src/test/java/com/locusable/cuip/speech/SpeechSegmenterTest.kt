package com.locusable.cuip.speech

import org.junit.Assert.*
import org.junit.Test

class SpeechSegmenterTest {
    @Test fun preservesPausesAndReturnsOneWholeUtterance() {
        val samples = FloatArray(16_000 * 30)
        for (i in 4000 until 16000) samples[i] = 0.05f
        for (i in 40000 until 440000) samples[i] = 0.05f
        val detector = SpeechSegmenter(probability = { if (it.any { sample -> sample != 0f }) 1f else 0f })
        for (end in 1600..samples.size step 1600) detector.accept(samples, end)
        val speech = detector.finish(samples.size)!!
        assertTrue(speech.start <= 4000)
        assertTrue(speech.end >= 440000)
        assertNull(detector.finish(samples.size))
    }
    @Test fun shortClickAndSilenceAreDiscarded() {
        val samples = FloatArray(80000)
        for (i in 0 until 1600) samples[i] = 0.5f
        val detector = SpeechSegmenter(probability = { if (it.any { sample -> sample != 0f }) 1f else 0f })
        detector.accept(samples, samples.size)
        assertNull(detector.finish(samples.size))
    }
}
