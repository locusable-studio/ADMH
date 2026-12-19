package com.locusable.admh.speech

import com.locusable.admh.speaker.*
import org.junit.Assert.*
import org.junit.Test

class TurnSentencesTest {
    private val me = SpeakerMatch(SpeakerStore.SELF_ID, "matched", .8f, isSelf = true)
    private val other = SpeakerMatch(status = "other")
    private val overlap = SpeakerMatch(status = "overlap")
    private val words = listOf(TimedText("谁来发", 0, 40), TimedText("我来", 40, 70), TimedText("发。", 70, 100))

    @Test fun replyWithoutPunctuationGetsItsOwnSpeaker() {
        val spans = listOf(SpeakerSpan(0,40,me,0), SpeakerSpan(40,100,other,1))
        val parts = turnSentences(words, spans)
        assertEquals(listOf("谁来发","我来发。"), parts.map { it.text })
        assertEquals(listOf("matched","other"), parts.map { matchForRange(it.start,it.end,spans).status })
    }

    @Test fun twoUnregisteredVoicesAreSeparateButUnnamed() {
        val spans = listOf(SpeakerSpan(0,40,other,0), SpeakerSpan(40,100,other,1))
        val parts = turnSentences(words, spans)
        assertEquals(2, parts.size)
        assertTrue(parts.all { matchForRange(it.start,it.end,spans).id == null })
    }

    @Test fun mixedAudioCannotBecomeASelfStatement() {
        for (next in listOf(other, overlap)) {
            val spans = listOf(SpeakerSpan(0,40,me),SpeakerSpan(40,100,next))
            val result = matchForRange(0,100,spans)
            assertEquals("unidentified", result.status)
            assertNull(result.id)
            assertFalse(result.isSelf)
            assertEquals(.4f, result.selfCoverage!!, .001f)
        }
        assertEquals("overlap", matchForRange(0,100,listOf(SpeakerSpan(0,100,overlap))).status)
    }

    @Test fun pausesAndDisabledRecognitionPreserveSentences() {
        val spans = listOf(SpeakerSpan(0,40,me,0), SpeakerSpan(40,70,SpeakerMatch(status="unidentified")),
            SpeakerSpan(70,100,me,0))
        assertEquals(timedSentences(words), turnSentences(words, spans))
        assertEquals(timedSentences(words), turnSentences(words, emptyList()))
        assertTrue(matchForRange(0,100,spans).isSelf)
    }

    @Test fun punctuationStaysWithPreviousTurn() {
        val text = listOf(TimedText("好",0,38), TimedText("，",38,40), TimedText("我来。",40,100))
        val spans = listOf(SpeakerSpan(0,40,other,1), SpeakerSpan(40,100,me,0))
        assertEquals(listOf("好，","我来。"), turnSentences(text, spans).map { it.text })
    }
}
