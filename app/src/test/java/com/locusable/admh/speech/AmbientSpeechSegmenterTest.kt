package com.locusable.admh.speech

import org.junit.Assert.*
import org.junit.Test

class AmbientSpeechSegmenterTest {
    @Test fun loudOnsetNeverReplaysTheQuietPrefix() {
        val audio = FloatArray(80_000) { if (it < 78_400) 0.0001f else 0.2f }
        var frames = 0
        val detector = SpeechSegmenter(probability = { frames++; 0f })
        for (end in 1600..audio.size step 1600) {
            val previous = frames
            detector.accept(audio, end)
            assertTrue(frames - previous in 3..4)
            assertEquals(end / 512, frames)
        }
        assertTrue(detector.shouldFinishRecording)
        assertNull(detector.finish(audio.size))
    }

    @Test fun softSpeechStartingAtFourPointFourSecondsSurvivesTheQuietBoundary() {
        val onset = 138 * 512
        val audio = FloatArray(200 * 512) { i ->
            when {
                i < onset || i >= 160 * 512 -> 0f
                i < 80_000 -> 0.0005f
                else -> 0.1f
            }
        }
        val detector = SpeechSegmenter(probability = { if (it.first() > 0f) 1f else 0f })
        for (end in 1600..80_000 step 1600) detector.accept(audio, end)
        assertFalse(detector.shouldFinishRecording)
        assertEquals(onset - 3200, detector.speechStart)
        detector.accept(audio, audio.size)
        assertTrue(detector.shouldFinishRecording)
        assertEquals(SpeechSegment(onset - 3200, 160 * 512 + 3200), detector.finish(audio.size))
    }

    @Test fun partialReadsFeedEachFrameExactlyOnceAndInOrder() {
        val audio = FloatArray(10 * 512) { it * 0.00001f }
        var frames = 0
        val detector = SpeechSegmenter(probability = { block ->
            val offset = frames++ * 512
            assertArrayEquals(audio.copyOfRange(offset, offset + 512), block, 0f)
            0f
        })
        for (end in 1..audio.size) detector.accept(audio, end)
        assertEquals(10, frames)
    }
}
