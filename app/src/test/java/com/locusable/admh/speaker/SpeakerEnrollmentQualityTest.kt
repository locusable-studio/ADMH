package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerEnrollmentQualityTest {
    @Test fun eachRecordingRequiresTwelveSecondsOfSpeech() {
        assertFalse(hasEnoughEnrollmentSpeech(12 * 16_000 - 1))
        assertTrue(hasEnoughEnrollmentSpeech(12 * 16_000))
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
