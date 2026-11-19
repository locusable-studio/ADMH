package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerIntervalsTest {
    @Test fun fractionalAdjacentBoundariesDoNotOverlap() {
        val boundary = 1.23456f
        assertEquals(listOf(SpeakerInterval(0,19752,0),SpeakerInterval(19752,48000,1)),
            speakerIntervals(listOf(SpeakerTurn(0f,boundary,0),SpeakerTurn(boundary,3f,1)),48000))
    }
    @Test fun overlapIsUnidentifiedWithoutDiscardingEitherSide() {
        assertEquals(listOf(SpeakerInterval(0,16000,0),SpeakerInterval(16000,32000,null,overlap = true),SpeakerInterval(32000,48000,1)),
            speakerIntervals(listOf(SpeakerTurn(0f,2f,0),SpeakerTurn(1f,3f,1)),48000))
    }
    @Test fun invalidAndEmptySegmentsDoNotCreateVoices() {
        assertEquals(listOf(SpeakerInterval(0,16000,null)),speakerIntervals(listOf(SpeakerTurn(Float.NaN,1f,0),SpeakerTurn(2f,1f,1)),16000))
        assertTrue(speakerIntervals(emptyList(),0).isEmpty())
    }
}
