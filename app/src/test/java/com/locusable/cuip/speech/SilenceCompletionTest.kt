package com.locusable.cuip.speech
import org.junit.Assert.*
import org.junit.Test
class SilenceCompletionTest {
    @Test fun initialSilenceEndsAfterFiveSeconds() {
        val segmenter = SpeechSegmenter()
        val samples = FloatArray(80000)
        segmenter.accept(samples, 79680)
        assertFalse(segmenter.shouldFinishRecording)
        assertTrue(segmenter.accept(samples, 80000).isEmpty())
        assertNull(segmenter.finish(80000))
        assertTrue(segmenter.shouldFinishRecording)
    }
    @Test fun speechResetsSilenceAndFinishesAfterThreeSeconds() {
        val segmenter = SpeechSegmenter()
        val samples = FloatArray(96000)
        for (i in 0 until 16000) samples[i] = 0.02f
        for (i in 24000 until 48000) samples[i] = 0.02f
        segmenter.accept(samples, 24000)
        assertFalse(segmenter.shouldFinishRecording)
        segmenter.accept(samples, 95680)
        assertFalse(segmenter.shouldFinishRecording)
        segmenter.accept(samples, 96000)
        assertTrue(segmenter.shouldFinishRecording)
    }
}
