package com.locusable.admh

import com.locusable.admh.application.memory.JournalAnswerStream
import org.junit.Assert.*
import org.junit.Test

class JournalAnswerStreamTest {
    @Test fun successTextNeverStreamsBeforeTheWrite() {
        for (json in listOf(
            """{"applied_answer":"改好了","answer":"两处名称"}""",
            """{"answer":"两处名称","applied_answer":"改好了"}"""
        )) {
            val updates = mutableListOf<String>()
            val stream = JournalAnswerStream { updates.add(it) }
            json.forEach { stream.append(it.toString()) }
            assertEquals("两处名称", updates.last())
            assertTrue(updates.all { "两处名称".startsWith(it) })
        }
    }

    @Test fun onlyAnswerIsVisibleBeforeCompletion() {
        val updates = mutableListOf<String>()
        val stream = JournalAnswerStream { updates.add(it) }
        stream.append("""{"links":["answer"],"changes":[{"answer":"隐藏"}],"proposal":"不展示","answer":"早""")
        assertEquals(listOf("早"), updates)
        stream.append("""上好","choices":["操作"]}""")
        assertEquals(listOf("早", "早上好"), updates)
    }

    @Test fun escapesCanSplitAtAnyCharacter() {
        val updates = mutableListOf<String>()
        val stream = JournalAnswerStream { updates.add(it) }
        val json = """{"answer":"第一行\n\"引号\"\\\u4e2d\ud840\udc00","links":["id"]}"""
        json.forEach { stream.append(it.toString()) }
        assertEquals("第一行\n\"引号\"\\中\uD840\uDC00", updates.last())
        assertTrue(updates.all { updates.last().startsWith(it) && !it.last().isHighSurrogate() })
    }

    @Test fun noAnswerProducesNoPreview() {
        JournalAnswerStream { fail(it) }.append("""{"proposal":"\"answer\":\"内容\"","links":[]}""")
    }
}
