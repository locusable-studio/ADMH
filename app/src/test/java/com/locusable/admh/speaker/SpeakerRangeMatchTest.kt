package com.locusable.admh.speaker

import org.junit.Assert.*
import org.junit.Test

class SpeakerRangeMatchTest {
    @Test fun confidentOtherIsNotUnidentified() {
        val other = SpeakerMatch(status="other", score=.3f)
        assertEquals("other", matchForRange(0, 100, listOf(SpeakerSpan(0,100,other))).status)
        assertEquals("unidentified", matchForRange(0, 100, listOf(SpeakerSpan(0,50,other),
            SpeakerSpan(50,100,SpeakerMatch("a","matched",.8f)))).status)
    }

    @Test fun clearSpeakerIsAttributedWithoutNamingMixedSpeech() {
        val a=SpeakerMatch("a","matched",.8f)
        val b=SpeakerMatch("b","matched",.9f)
        assertEquals("a",matchForRange(0,100,listOf(SpeakerSpan(0,100,a))).id)
        assertEquals("unidentified",matchForRange(0,100,listOf(SpeakerSpan(0,50,a),SpeakerSpan(50,100,b))).status)
    }
    @Test fun disabledAudioIsNeverRetroactivelyIdentified() {
        assertEquals("disabled",matchForRange(0,100,listOf(SpeakerSpan(0,100,SpeakerMatch()))).status)
    }
    @Test fun unidentifiedRangeKeepsBestOverlappingScore() {
        val spans = listOf(
            SpeakerSpan(0, 45, SpeakerMatch(status = "other", score = .552f)),
            SpeakerSpan(45, 100, SpeakerMatch(status = "unidentified")),
            SpeakerSpan(100, 200, SpeakerMatch("outside", "matched", .99f)),
        )
        val result = matchForRange(0, 100, spans)
        assertEquals("unidentified", result.status)
        assertNull(result.id)
        assertEquals(.552f, result.score, 0f)
    }
    @Test fun multipleTurnsOfSamePersonCanSupportOneSentence() {
        val a=SpeakerMatch("a","matched",.8f)
        assertEquals("a",matchForRange(0,100,listOf(SpeakerSpan(0,45,a),
            SpeakerSpan(45,55,SpeakerMatch(status="unidentified")),SpeakerSpan(55,100,a))).id)
    }

    @Test fun multipleSelfProfilesContributeToTheSameSpeakerCoverage() {
        val first = SpeakerMatch("self-a", "matched", .9f, isSelf = true)
        val second = SpeakerMatch("self-b", "matched", .8f, isSelf = true)
        val spans = listOf(SpeakerSpan(0, 50, first), SpeakerSpan(50, 100, second))
        assertEquals(second, matchForRange(0, 100, spans))
        assertEquals("unidentified", matchForRange(0, 100, listOf(
            spans.first(), SpeakerSpan(50, 100, second.copy(isSelf = false)),
        )).status)
    }
}
