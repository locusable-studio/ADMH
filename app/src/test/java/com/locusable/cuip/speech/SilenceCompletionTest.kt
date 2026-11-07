package com.locusable.cuip.speech
import org.junit.Assert.*
import org.junit.Test
class SilenceCompletionTest {
    @Test fun initialSilenceEndsAfterTwoAndHalfSeconds() {
        val segmenter = SpeechSegmenter()
        val samples = FloatArray(40000)
        segmenter.accept(samples, 39680)
        assertFalse(segmenter.shouldFinishRecording)
        assertTrue(segmenter.accept(samples, 40000).isEmpty())
        assertNull(segmenter.finish(40000))
        assertTrue(segmenter.shouldFinishRecording)
    }
    @Test fun speechResetsSilenceAndFinishesAfterOneAndHalfSeconds() {
        val segmenter = SpeechSegmenter()
        val samples = FloatArray(72000)
        for (i in 0 until 16000) samples[i] = 0.02f
        for (i in 24000 until 48000) samples[i] = 0.02f
        segmenter.accept(samples, 24000)
        assertFalse(segmenter.shouldFinishRecording)
        segmenter.accept(samples, 71680)
        assertFalse(segmenter.shouldFinishRecording)
        segmenter.accept(samples, 72000)
        assertTrue(segmenter.shouldFinishRecording)
    }
}
