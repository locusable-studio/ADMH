package com.locusable.admh

import com.locusable.admh.domain.text.isLowInformationTranscript
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptNoiseTest {
    @Test fun shortFillersAndKanaAreLowInformation() {
        assertTrue(isLowInformationTranscript("Yeah."))
        assertTrue(isLowInformationTranscript("嗯。"))
        assertTrue(isLowInformationTranscript("嗯嗯嗯。"))
        assertTrue(isLowInformationTranscript("あ。"))
        assertTrue(isLowInformationTranscript("Okay."))
        assertTrue(isLowInformationTranscript("ああ、"))
    }

    @Test fun meaningfulShortFragmentsAndSentencesAreKept() {
        assertFalse(isLowInformationTranscript("就20分"))
        assertFalse(isLowInformationTranscript("的原因？"))
        assertFalse(isLowInformationTranscript("周五交付"))
        assertFalse(isLowInformationTranscript("明天下午三点开会"))
        assertFalse(isLowInformationTranscript("Okay, let's ship tomorrow"))
    }
}
