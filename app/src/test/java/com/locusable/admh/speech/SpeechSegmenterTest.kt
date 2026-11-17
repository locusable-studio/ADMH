package com.locusable.admh.speech

import org.junit.Assert.*
import org.junit.Test

class SpeechSegmenterTest {
    @Test fun briefTriggerFollowedByUncertainNoiseIsNotSpeech() {
        var frame = 0
        val detector = SpeechSegmenter(probability = { if (frame++ == 0) 0.8f else 0.4f })
        detector.accept(FloatArray(16000), 16000)
        assertNull(detector.finish(16000))
        detector.close()
    }

    @Test fun confirmedSpeechKeepsQuietEnding() {
        var frame = 0
        val detector = SpeechSegmenter(probability = { if (frame++ < 5) 0.8f else 0.4f })
        detector.accept(FloatArray(16000), 16000)
        assertEquals(16000, detector.finish(16000)!!.end)
        detector.close()
    }

    @Test fun newSpeechRunMustBeConfirmedAgain() {
        var frame = 0
        val detector = SpeechSegmenter(probability = {
            when (frame++) {
                in 0..4 -> 0.8f
                5 -> 0f
                6 -> 0.8f
                else -> 0.4f
            }
        })
        detector.accept(FloatArray(16000), 16000)
        assertEquals(2560 + 3200, detector.finish(16000)!!.end)
        detector.close()
    }

    @Test fun unevenReadsDeliverExactlyTheOriginalWindows() {
        val samples = FloatArray(4097) { it / 4097f }
        val windows = mutableListOf<FloatArray>()
        val detector = SpeechSegmenter(probability = { windows += it.copyOf(); 0f })
        for (end in listOf(13, 511, 512, 780, 1600, 3001, 4097)) detector.accept(samples, end)
        assertEquals(8, windows.size)
        windows.forEachIndexed { index, window ->
            assertArrayEquals(samples.copyOfRange(index * 512, (index + 1) * 512), window, 0f)
        }
        detector.close()
    }

    @Test fun finishesAfterSpeechPauseButKeepsShortHesitation() {
        val samples = FloatArray(48_000) { if (it < 16_000) 0.1f else 0f }
        val detector = SpeechSegmenter(probability = { if (it.any { value -> value != 0f }) 1f else 0f })
        detector.accept(samples, 24_000)
        assertFalse(detector.shouldFinishRecording)
        detector.accept(samples, 40_000)
        assertTrue(detector.shouldFinishRecording)
        detector.close()
    }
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
