package com.locusable.cuip.speech
import org.junit.Assert.*
import org.junit.Test
class SilenceCompletionTest {
    @Test fun initialSilenceEndsAtFiveSeconds() {
        val detector = SpeechSegmenter()
        val samples = FloatArray(80000)
        detector.accept(samples, 79680)
        assertFalse(detector.shouldFinishRecording)
        detector.accept(samples, 80000)
        assertTrue(detector.shouldFinishRecording)
        assertNull(detector.finish(80000))
    }
    @Test fun speechResetsThreeSecondSilenceTimeout() {
        val detector = SpeechSegmenter()
        val samples = FloatArray(96000)
        for (i in 0 until 16000) samples[i] = 0.02f
        for (i in 24000 until 48000) samples[i] = 0.02f
        detector.accept(samples, 95680)
        assertFalse(detector.shouldFinishRecording)
        detector.accept(samples, 96000)
        assertTrue(detector.shouldFinishRecording)
        assertNotNull(detector.finish(samples.size))
    }
}
