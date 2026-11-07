package com.locusable.cuip.speech

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class LiveTranscriptionTest {
    @Test fun keepsSentencesAndNeverRecognizesWholeRecording() = runBlocking {
        withTimeout(2000) {
            val drafts = Channel<String>(Channel.UNLIMITED)
            val calls = mutableListOf<Int>()
            val live = LiveTranscription({ calls += it.size; "句" + it.size }, { drafts.trySend(it) })
            val result = live.record { emit ->
                emit(FloatArray(1))
                assertEquals("句1", drafts.receive())
                emit(FloatArray(2))
            }
            assertEquals(listOf(1, 2), calls)
            assertEquals("句1 句2", result)
        }
    }

    @Test fun stopDrainsPendingSentences() = runBlocking {
        withTimeout(2000) {
            val live = LiveTranscription({ delay(20); "句" + it.size }, {})
            assertEquals("句1 句2", live.record { emit ->
                emit(FloatArray(1))
                emit(FloatArray(2))
            })
        }
    }

    @Test fun finishEmitsTrailingSpeechOnlyOnce() {
        val segmenter = SpeechSegmenter()
        val samples = FloatArray(8000) { 0.1f }
        assertTrue(segmenter.accept(samples, samples.size).isEmpty())
        assertEquals(SpeechSegment(0, 8000), segmenter.finish(samples.size))
        assertNull(segmenter.finish(samples.size))
    }
}
