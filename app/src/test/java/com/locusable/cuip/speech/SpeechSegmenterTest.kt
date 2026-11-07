package com.locusable.cuip.speech

import org.junit.Assert.*
import org.junit.Test

class SpeechSegmenterTest {
    @Test fun silenceDoesNotGenerateSentences() {
        assertTrue(SpeechSegmenter().accept(FloatArray(16000 * 10), 16000 * 10).isEmpty())
    }

    @Test fun pauseEmitsOnlyOnceAndRetainsVoiceEdges() {
        val samples = FloatArray(32000)
        for (i in 4000 until 16000) samples[i] = 0.05f
        val segmenter = SpeechSegmenter()
        assertTrue(segmenter.accept(samples, 24000).isEmpty())
        val segments = segmenter.accept(samples, samples.size)
        assertEquals(1, segments.size)
        assertTrue(segments.single().start <= 4000)
        assertTrue(segments.single().end >= 16000)
        assertTrue(segmenter.accept(samples, samples.size).isEmpty())
    }

    @Test fun uninterruptedSpeechIsBoundedAndSegmentsDoNotOverlap() {
        val samples = FloatArray(16000 * 30) { 0.05f }
        val segments = SpeechSegmenter().accept(samples, samples.size)
        assertEquals(2, segments.size)
        assertEquals(0, segments[0].start)
        assertEquals(16000 * 12, segments[0].end)
        assertEquals(segments[0].end, segments[1].start)
    }

    @Test fun shortClickIsNotASentence() {
        val samples = FloatArray(32000)
        for (i in 0 until 1600) samples[i] = 0.5f
        assertTrue(SpeechSegmenter().accept(samples, samples.size).isEmpty())
    }
}
