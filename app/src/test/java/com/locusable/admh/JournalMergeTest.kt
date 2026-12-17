package com.locusable.admh

import com.locusable.admh.data.memory.EntryDraft
import com.locusable.admh.data.memory.JournalBlock
import org.junit.Assert.*
import org.junit.Test

class JournalMergeTest {
    private val topic = JournalBlock("topic", 1000, "note", "上线计划", "待联调", "meeting", setOf("project"), false, 1)
    private val addition = EntryDraft("进度", "周五上线", sources = setOf("s2"), mergeInto = topic)

    @Test fun supplementsKeepTheOriginalTopicAndNewEvidence() {
        val merged = addition.forCommit()
        assertEquals("上线计划", merged.title)
        assertEquals("待联调\n周五上线", merged.body)
        assertEquals(setOf("s2"), merged.sources)
        assertEquals("meeting", merged.mergeInto?.parent)
        assertEquals("周五上线", addition.copy(mergeInto = topic.copy(body = "")).forCommit().body)
    }

    @Test fun mergingCannotReplaceStructuredRecordsOrMoveTopics() {
        for (invalid in listOf(
            addition.copy(mergeInto = topic.copy(kind = "todo")),
            addition.copy(kind = "ledger"),
            addition.copy(parentIndex = 0),
            addition.copy(existingRoot = topic),
            addition.copy(body = " "),
            addition.copy(body = "长".repeat(4000))
        )) assertTrue(runCatching { invalid.forCommit() }.exceptionOrNull() is IllegalArgumentException)
    }
}
