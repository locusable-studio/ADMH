package com.locusable.admh.capture

import com.locusable.admh.ui.components.shouldLoadNextPage
import com.locusable.admh.ui.memory.loadTimelinePages
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AutomaticPaginationTest {
    @Test fun onlyLoadsNearVisibleEnd() {
        assertFalse(shouldLoadNextPage(0, -1))
        assertFalse(shouldLoadNextPage(30, 12))
        assertTrue(shouldLoadNextPage(30, 26))
        assertTrue(shouldLoadNextPage(1, 0))
    }

    @Test fun appendsWithoutReadingExistingPages() = runBlocking {
        val seen = mutableListOf<Int?>()
        val page = loadTimelinePages(3, 2, 4, { a: Int, b -> a >= b }, initialRows = listOf(1, 2, 3, 4)) { _, cursor ->
            seen.add(cursor)
            (1..7).filter { cursor == null || it > cursor }.take(2)
        }
        assertEquals(listOf(4), seen)
        assertEquals((1..6).toList(), page.rows)
        assertTrue(page.hasMore)
    }

    @Test fun exactFullLastPageTerminatesOnNextRequest() = runBlocking {
        val page = loadTimelinePages(3, 2, 4, { a: Int, b -> a >= b }, initialRows = listOf(1, 2, 3, 4)) { _, _ -> emptyList<Int>() }
        assertEquals(listOf(1, 2, 3, 4), page.rows)
        assertFalse(page.hasMore)
    }

    @Test fun tiedTimesUseIdToAdvanceWithoutSkipping() = runBlocking {
        val data = listOf(1L to "a", 1L to "b", 1L to "c", 2L to "a", 2L to "b")
        val page = loadTimelinePages(3, 2, null as Pair<Long, String>?,
            { a, b -> a.first > b.first || (a.first == b.first && a.second >= b.second) }) { _, cursor ->
            data.filter { cursor == null || it.first > cursor.first || (it.first == cursor.first && it.second > cursor.second) }.take(2)
        }
        assertEquals(data, page.rows)
        assertFalse(page.hasMore)
    }
}
