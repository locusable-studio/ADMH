package com.locusable.admh.speaker

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpeakerRecognitionWindowTest {
    @Test fun disabledAndOldAudioNeverReachRecognition() = runBlocking {
        for (enabledSince in listOf(-1L, 2000L)) {
            val spans = identifyEnabledAudio(FloatArray(16000), 1000, { enabledSince }) { error("Must skip") }
            assertEquals("disabled", spans.single().match.status)
        }
    }

    @Test fun onlyAudioAfterEnableTimeIsRecognized() = runBlocking {
        val spans = identifyEnabledAudio(FloatArray(32000) { it.toFloat() }, 1000, { 2000L }) {
            assertEquals(16000, it.size)
            assertEquals(16000f, it.first())
            listOf(SpeakerSpan(0, it.size, SpeakerMatch("speaker", "matched")))
        }
        assertEquals(SpeakerSpan(0, 16000, SpeakerMatch()), spans.first())
        assertEquals(16000, spans.last().start)
        assertEquals(32000, spans.last().end)
    }

    @Test fun togglingDuringRecognitionDiscardsStaleMatches() = runBlocking {
        var setting = 0L
        val spans = identifyEnabledAudio(FloatArray(16000), 1000, { setting }) {
            setting = -1
            listOf(SpeakerSpan(0, it.size, SpeakerMatch("speaker", "matched")))
        }
        assertEquals("disabled", spans.single().match.status)
    }
}
