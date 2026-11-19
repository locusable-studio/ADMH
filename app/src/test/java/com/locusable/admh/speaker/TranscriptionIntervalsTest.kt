package com.locusable.admh.speaker

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptionIntervalsTest {
    private fun intervals(vararg turns: SpeakerTurn): List<SpeakerInterval> =
        transcriptionIntervals(speakerIntervals(turns.toList(), 48000), turns.toList())

    @Test fun joinsShortSilentPauseForSameSpeaker() {
        assertEquals(listOf(SpeakerInterval(0,48000,0)), intervals(
            SpeakerTurn(0f,1f,0), SpeakerTurn(1.2f,3f,0)))
    }

    @Test fun preservesSpeakerChange() {
        assertEquals(listOf(SpeakerInterval(0,16000,0), SpeakerInterval(16000,19200,null),
            SpeakerInterval(19200,48000,1)), intervals(SpeakerTurn(0f,1f,0), SpeakerTurn(1.2f,3f,1)))
    }

    @Test fun preservesOverlappingSpeechEvenBetweenSameSpeaker() {
        assertEquals(listOf(SpeakerInterval(0,16000,0), SpeakerInterval(16000,19200,null,overlap = true),
            SpeakerInterval(19200,48000,0)), intervals(SpeakerTurn(0f,3f,0), SpeakerTurn(1f,1.2f,1)))
    }

    @Test fun preservesLongPauseAndAudioEdges() {
        val turns = listOf(SpeakerTurn(0.2f,1f,0), SpeakerTurn(2f,2.8f,0))
        val original = speakerIntervals(turns,48000)
        assertEquals(original, transcriptionIntervals(original,turns))
    }
}
