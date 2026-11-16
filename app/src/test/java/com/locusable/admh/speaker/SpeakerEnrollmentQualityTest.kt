package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerEnrollmentQualityTest {
    @Test fun insufficientSpeechDoesNotProduceWindows() {
        assertTrue(enrollmentWindows(FloatArray(12 * 16000 - 1)).isEmpty())
    }
    @Test fun windowsCoverWholeRecordingWithoutOverlapOrLoss() {
        val samples = FloatArray(12 * 16000 + 2) { it.toFloat() }
        val windows = enrollmentWindows(samples)
        assertEquals(3, windows.size)
        assertArrayEquals(samples, windows.fold(FloatArray(0)) { a, b -> a + b }, 0f)
    }
    @Test fun consistentVoiceProducesNormalizedProfile() {
        val vector = consistentEnrollment(listOf(floatArrayOf(1f, 0f), floatArrayOf(.9f, .1f), floatArrayOf(1f, .1f)))
        assertNotNull(vector)
        assertTrue(SpeakerMath.cosine(vector!!, floatArrayOf(1f, 0f)) > .99f)
    }
    @Test fun differentVoiceInOnePartIsRejected() {
        assertNull(consistentEnrollment(listOf(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f), floatArrayOf(0f, 1f))))
    }
    @Test fun invalidOrMismatchedVectorsAreRejected() {
        assertNull(consistentEnrollment(listOf(floatArrayOf(1f), floatArrayOf(1f, 0f))))
        assertNull(consistentEnrollment(listOf(floatArrayOf(1f), floatArrayOf(Float.NaN))))
    }
}
