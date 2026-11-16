package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryTranscriptQuality

import org.junit.Assert.*
import org.junit.Test

class MemoryTranscriptQualityTest {
    @Test fun quietAndVeryShortAudioNeverReachesRecognition() {
        assertFalse(MemoryTranscriptQuality.audible(FloatArray(16000), 0, 16000))
        assertFalse(MemoryTranscriptQuality.audible(FloatArray(16000) { 0.001f }, 0, 16000))
        assertFalse(MemoryTranscriptQuality.audible(FloatArray(1000) { 0.1f }, 0, 1000))
        assertTrue(MemoryTranscriptQuality.audible(FloatArray(16000) { if (it % 2 == 0) 0.03f else -0.03f }, 0, 16000))
    }
}
