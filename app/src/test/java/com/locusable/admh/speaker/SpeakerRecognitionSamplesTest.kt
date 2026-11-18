package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerRecognitionSamplesTest {
    @Test fun boundedWindowsIncludeBothEnds() {
        assertTrue(recognitionWindows(FloatArray(3999)).isEmpty())
        assertEquals(1,recognitionWindows(FloatArray(16000)).size)
        val windows = recognitionWindows(FloatArray(160000) { it.toFloat() })
        assertEquals(2,windows.size)
        assertTrue(windows.all { it.size == 64000 })
        assertEquals(0f,windows.first().first(),0f)
        assertEquals(159999f,windows.last().last(),0f)
    }
    @Test fun vectorsAreNormalizedBeforeAveraging() {
        assertArrayEquals(floatArrayOf(.70710677f,.70710677f),
            meanSpeakerEmbedding(listOf(floatArrayOf(10f,0f),floatArrayOf(0f,1f))),.0001f)
        assertNull(meanSpeakerEmbedding(emptyList()))
        assertNull(meanSpeakerEmbedding(listOf(floatArrayOf(0f,0f))))
        assertNull(meanSpeakerEmbedding(listOf(floatArrayOf(1f),floatArrayOf(1f,2f))))
    }
}
