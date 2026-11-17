package com.locusable.admh.speech

import org.junit.Assert.*
import org.junit.Test

class TimedTranscriptTest {
    @Test fun preservesOriginalMixedLanguageTextAndSentenceTimes() {
        val result=timedTranscript("你好。 Hello world!",arrayOf("你","好","。","▁Hello","▁world","!"),
            floatArrayOf(.2f,.4f,.5f,1f,1.4f,1.8f),32000)
        assertTrue(result.aligned)
        assertEquals(listOf("你好。","Hello world!"),result.parts.map { it.text })
        assertEquals(3200,result.parts.first().start)
        assertEquals(16000,result.parts.last().start)
    }
    @Test fun doesNotSplitEnglishSubwordsAtForcedBoundary() {
        val result=timedTranscript("test transcription done",arrayOf("▁test","▁trans","cription","▁done"),
            floatArrayOf(55f,57.9f,58.2f,59f),960000)
        val split=transcriptWindow(result,960000,true,0)
        assertEquals("test",split.committed.joinToString("") { it.text }.trim())
        assertEquals((57.9f*16000).toInt(),split.retainedFrom)
    }
    @Test fun finalChunkFlushesRetainedWords() {
        val result=timedTranscript("继续说完。",arrayOf("继","续","说","完","。"),floatArrayOf(.1f,.2f,.3f,.4f,.5f),16000)
        val split=transcriptWindow(result,16000,false,0)
        assertNull(split.retainedFrom)
        assertEquals("继续说完。",timedSentences(split.committed).single().text)
    }
    @Test fun missingOrInconsistentTimestampsKeepTextInsteadOfInventingAlignment() {
        for (timestamps in listOf(floatArrayOf(),floatArrayOf(Float.NaN),floatArrayOf(-1f))) {
            val result=timedTranscript("正文",arrayOf("正文"),timestamps,16000)
            assertFalse(result.aligned)
            assertEquals("正文",result.parts.single().text)
        }
        assertFalse(timedTranscript("21",arrayOf("二十一"),floatArrayOf(.1f),16000).aligned)
    }
    @Test fun retainedContextDoesNotEmitAlreadyCommittedWords() {
        val result=TimedTranscript("old new",listOf(),true,listOf(TimedText("old ",0,1000),TimedText("new",1000,2000)))
        assertEquals("new",transcriptWindow(result,3000,false,1000).committed.single().text)
    }    @Test fun punctuationOnlyDoesNotBecomeAMemoryOrShiftFollowingTimestamps() {
        assertTrue(timedSentences(listOf(TimedText(".",0,100))).isEmpty())
        val parts=timedSentences(listOf(TimedText("。",0,100),TimedText("嗯。",100,200),TimedText("123。",200,300)))
        assertEquals(listOf("嗯。","123。"),parts.map { it.text })
        assertEquals(100,parts.first().start)
        assertEquals(300,parts.last().end)
    }

}
