package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerSamplesTest {
    @Test fun poolsSameSpeakerWithoutMixingOthersOrUncertainAudio() {
        val samples = FloatArray(10) { it.toFloat() }
        val grouped = speakerSamples(samples, listOf(
            SpeakerInterval(0, 2, 1), SpeakerInterval(2, 4, null),
            SpeakerInterval(4, 7, 2), SpeakerInterval(7, 10, 1)))
        assertEquals(setOf(1, 2), grouped.keys)
        assertArrayEquals(floatArrayOf(0f, 1f, 7f, 8f, 9f), grouped.getValue(1), 0f)
        assertArrayEquals(floatArrayOf(4f, 5f, 6f), grouped.getValue(2), 0f)
    }

    @Test fun shortTurnsCanSupplyEnoughEvidenceTogether() {
        val samples = FloatArray(48000) { 0.1f }
        val grouped = speakerSamples(samples, listOf(
            SpeakerInterval(0, 16000, 0), SpeakerInterval(16000, 32000, null),
            SpeakerInterval(32000, 48000, 0)))
        assertEquals(32000, grouped.getValue(0).size)
    }
}
