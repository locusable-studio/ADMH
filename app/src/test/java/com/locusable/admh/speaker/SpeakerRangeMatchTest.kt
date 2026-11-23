package com.locusable.admh.speaker

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeakerRangeMatchTest {
    @Test fun selfNeedsMoreThanFortyPercentCoverage() {
        val self = SpeakerMatch("self", "matched", 0.31f, isSelf = true)
        val atBoundary = matchForRange(0, 100, listOf(SpeakerSpan(0, 40, self)))
        assertEquals("unidentified", atBoundary.status)
        assertEquals(0.40f, atBoundary.selfCoverage!!, 0f)

        val aboveBoundary = matchForRange(0, 100, listOf(SpeakerSpan(0, 20, self), SpeakerSpan(50, 71, self)))
        assertEquals("matched", aboveBoundary.status)
        assertEquals(0.41f, aboveBoundary.selfCoverage!!, 0f)
    }

    @Test fun scoreAtThresholdDoesNotCountTowardSelfCoverage() {
        val self = SpeakerMatch("self", "matched", 0.30f, isSelf = true)
        val result = matchForRange(0, 100, listOf(SpeakerSpan(0, 100, self)))
        assertEquals("unidentified", result.status)
        assertEquals(0f, result.selfCoverage!!, 0f)
    }
}
