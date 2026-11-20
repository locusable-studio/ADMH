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
}
