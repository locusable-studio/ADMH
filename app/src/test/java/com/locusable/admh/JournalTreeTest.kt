package com.locusable.admh

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.ui.memory.TimelineHead
import com.locusable.admh.ui.memory.expandable
import com.locusable.admh.ui.memory.journalTree
import org.junit.Assert.*
import org.junit.Test

class JournalTreeTest {
    private fun note(id: String, parent: String? = null, body: String = "") =
        JournalBlock(id, 0L, "note", id, body, parent, emptySet(), false, 0)

    private val records = listOf(
        note("earlier", body = "正文"), note("meeting", body = "摘要"),
        note("first", "meeting"), note("nested", "first"), note("last", "meeting", "议题正文")
    )

    @Test fun timelineOnlyMarksANewerHeadAndNotDeletionOrAnotherPageOfHistory() {
        val newest = TimelineHead("latest", 500)
        assertTrue(newest.isNewerThan("seen", 400) { false })
        assertTrue(newest.isNewerThan("same-time", 500) { it == "same-time" })
        assertFalse(newest.isNewerThan("deleted", 500) { false })
        assertFalse(newest.isNewerThan("later", 600) { true })
        assertFalse(newest.isNewerThan("latest", 500) { true })
        assertFalse(newest.isNewerThan("latest", 400) { true })
    }

    @Test fun connectorEndsAtLastSiblingAndContinuesPastNestedTopics() {
        val rows = journalTree(records, emptySet())
        assertEquals(listOf("meeting", "first", "nested", "last", "earlier"), rows.map { it.block.id })
        assertEquals(2, rows.first().children)
        assertTrue(rows[1].first && !rows[1].last)
        assertTrue(rows[2].first && rows[2].last)
        assertEquals(listOf(1), rows[2].continuing)
        assertTrue(!rows[3].first && rows[3].last)
        assertTrue(rows[3].continuing.isEmpty())
        assertTrue(rows[3].expandable)
        assertFalse(rows.last().expandable)
    }

    @Test fun detailKeepsOnlyItsOwnBranchInMeetingOrder() {
        val rows = journalTree(records, emptySet(), "meeting")
        assertEquals(listOf("first", "nested", "last"), rows.map { it.block.id })
        assertEquals(listOf(1, 2, 1), rows.map { it.depth })
        assertEquals(journalTree(records, emptySet()).subList(1, 4), rows)
        assertEquals(listOf("first", "last"), journalTree(records, setOf("first"), "meeting").map { it.block.id })
        assertTrue(journalTree(records, setOf("meeting"), "meeting").isEmpty())
    }

    @Test fun openingATopicRestartsItsTreeWithoutSiblingConnectors() {
        val child = journalTree(records, setOf("meeting"), "first").single()
        assertEquals("nested", child.block.id)
        assertEquals(1, child.depth)
        assertTrue(child.first && child.last)
        assertTrue(child.continuing.isEmpty())
        assertTrue(journalTree(records, emptySet(), "nested").isEmpty())
    }

    @Test fun foldingKeepsSummaryAndIndependentTopicState() {
        val folded = journalTree(records, setOf("meeting", "first"))
        assertEquals(listOf("meeting", "earlier"), folded.map { it.block.id })
        assertEquals("摘要", folded.first().block.body)
        assertEquals(2, folded.first().children)
        val reopened = journalTree(records, setOf("first"))
        assertEquals(listOf("meeting", "first", "last", "earlier"), reopened.map { it.block.id })
        assertTrue(reopened[1].expandable)
        assertTrue(reopened[2].last)
    }
}
