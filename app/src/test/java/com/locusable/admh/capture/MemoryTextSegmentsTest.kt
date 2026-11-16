package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryTextSegments

import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryTextSegmentsTest {
    @Test fun preservesClausesAndQuotedSpeech() {
        assertEquals(listOf("明天讨论方案，先准备材料。", "他说：“下午见。”", "然后离开了。", "还有预算没定"),
            MemoryTextSegments.split("明天讨论方案，先准备材料。他说：“下午见。”然后离开了。还有预算没定"))
    }
    @Test fun keepsRepeatedPunctuationWithSentence() {
        assertEquals(listOf("真的吗？！", "他说：“是的。”", "下一件事。"),
            MemoryTextSegments.split("真的吗？！他说：“是的。”下一件事。"))
    }
    @Test fun preservesDecimalAndUnpunctuatedSpeech() {
        assertEquals(listOf("Budget is 3.5 million.", "Please confirm!"), MemoryTextSegments.split("Budget is 3.5 million. Please confirm!"))
        assertEquals(listOf("没有标点时保留整段"), MemoryTextSegments.split("没有标点时保留整段"))
    }
}
