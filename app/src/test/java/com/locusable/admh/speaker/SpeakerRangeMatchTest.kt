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
    @Test fun multipleTurnsOfSamePersonCanSupportOneSentence() {
        val a=SpeakerMatch("a","matched",.8f)
        assertEquals("a",matchForRange(0,100,listOf(SpeakerSpan(0,45,a),
            SpeakerSpan(45,55,SpeakerMatch(status="unidentified")),SpeakerSpan(55,100,a))).id)
    }
}
