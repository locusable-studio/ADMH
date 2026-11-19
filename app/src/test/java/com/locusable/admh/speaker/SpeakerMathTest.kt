package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerMathTest {
    private fun person(id:String, vector:FloatArray)=SpeakerProfile(id,id,vector,false,0)
    @Test fun refusesInvalidVectorsAndAmbiguousMatches() {
        assertNull(SpeakerMath.normalize(floatArrayOf(Float.NaN,0f)))
        assertNull(SpeakerMath.normalize(floatArrayOf(0f,0f)))
        assertEquals("unidentified",SpeakerMath.match(null,emptyList()).status)
        val profiles=listOf(person("a",floatArrayOf(1f,0f)),person("b",floatArrayOf(.99f,.01f)))
        assertEquals("unidentified",SpeakerMath.match(floatArrayOf(1f,0f),profiles).status)
    }
    @Test fun selfSamplesDoNotCompeteWithEachOther() {
        val voice = floatArrayOf(1f, 0f)
        val first = person("first", voice).copy(isSelf = true)
        val second = person("second", floatArrayOf(.99f, .01f)).copy(isSelf = true)
        val other = person("other", floatArrayOf(.98f, .02f))
        assertEquals("first", SpeakerMath.match(voice, listOf(first, second)).id)
        assertEquals("unidentified", SpeakerMath.match(voice, listOf(first, second, other)).status)
    }
    @Test fun matchesKnownAndSeparatesUnknown() {
        val profiles=listOf(person("a",floatArrayOf(1f,0f)))
        assertEquals("a",SpeakerMath.match(floatArrayOf(10f,0f),profiles).id)
        assertEquals("a", SpeakerMath.match(floatArrayOf(.55f, .835f), profiles).id)
        assertEquals("other", SpeakerMath.match(floatArrayOf(.49f, .872f), profiles).status)
        assertEquals("other",SpeakerMath.match(floatArrayOf(0f,1f),profiles).status)
    }
    @Test fun neverJoinsDifferentOrUnknownPeople() {
        assertTrue(SpeakerMath.canJoin(SpeakerMatch("a","matched"),SpeakerMatch("a","matched")))
        assertFalse(SpeakerMath.canJoin(SpeakerMatch("a","matched"),SpeakerMatch("b","matched")))
        assertFalse(SpeakerMath.canJoin(SpeakerMatch(status="other"),SpeakerMatch(status="other")))
        assertFalse(SpeakerMath.canJoin(SpeakerMatch(status="unidentified"),SpeakerMatch(status="unidentified")))
        assertTrue(SpeakerMath.canJoin(SpeakerMatch(),SpeakerMatch()))
    }
}
