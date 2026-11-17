package com.locusable.admh.capture

import com.locusable.admh.domain.memory.isSingleCharacterMemory

import org.junit.Assert.*
import org.junit.Test

class MemoryDisplayFilterTest {
    @Test fun ignoresPunctuationAndWhitespaceAndCountsUnicodeCharacters() {
        listOf("", ".", "。！？", " ", "嗯", "啊。", "「好」！", "  哦，\n", "𠮷。", "1!", "嗯嗯。", "嗯，嗯！", "哈 哈\n哈", "𠮷，𠮷", "111").forEach {
            assertTrue(it, isSingleCharacterMemory(it))
        }
        listOf("嗯啊", "好 的", "明天见。", "12", "𠮷好", "嗯嗯啊", "你好你好").forEach {
            assertFalse(it, isSingleCharacterMemory(it))
        }
    }
}
