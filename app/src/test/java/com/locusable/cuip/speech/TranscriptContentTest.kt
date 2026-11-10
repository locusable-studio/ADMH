package com.locusable.cuip.speech

import com.locusable.cuip.domain.text.hasTranscriptContent
import org.junit.Assert.*
import org.junit.Test

class TranscriptContentTest {
    @Test fun rejectsOnlyPunctuationAndWhitespace() {
        listOf("", " \n\t", "，。！？……——", "...!?;:'\"()[]{}", "　， 。\n").forEach { assertFalse(hasTranscriptContent(it)) }
        listOf("嗯。", "123", "hello!", "钥匙在抽屉。", "👍").forEach { assertTrue(hasTranscriptContent(it)) }
    }
}
