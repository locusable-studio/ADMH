package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerEnrollmentSessionTest {
    @Test fun recordingContinuesPastFormerAutomaticStopUntilUserFinishes() {
        val session = SpeakerEnrollment.Session()
        session.startPart()
        val audio = ShortArray(16_000 * 16) { 100 }
        session.append(audio, audio.size)
        assertFalse(session.finishRequested)
        assertEquals(audio.size, session.sampleCount())
        session.finishPart()
        assertTrue(session.finishRequested)
        assertEquals(audio.size, session.stopPart().size)
        session.close()
    }

    @Test fun nextRecordingRequiresItsOwnFinishAndDoesNotReuseAudio() {
        val session = SpeakerEnrollment.Session()
        session.startPart()
        session.append(shortArrayOf(100), 1)
        session.finishPart()
        session.stopPart()
        session.startPart()
        assertFalse(session.finishRequested)
        assertEquals(0, session.sampleCount())
        session.append(shortArrayOf(200, 300), 2)
        session.finishPart()
        assertEquals(2, session.stopPart().size)
        session.close()
    }
}
