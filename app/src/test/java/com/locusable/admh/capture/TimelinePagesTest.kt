package com.locusable.admh.capture

import com.locusable.admh.ui.memory.loadTimelinePages

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TimelinePagesTest {
    @Test fun refreshRetainsPreviouslyLoadedBoundaryAndPaginationCanContinue() = runBlocking {
        val data = (1..160).reversed().toList()
        suspend fun load(pages: Int, boundary: Int?) = loadTimelinePages(pages,50,boundary,{a,b -> a<=b}) { _,cursor ->
            data.filter { cursor==null || it<cursor }.take(50)
        }
        val refreshed=load(2,51)
        assertEquals(150,refreshed.rows.size)
        assertTrue(refreshed.rows.contains(51))
        assertTrue(refreshed.hasMore)
        val next=load(4,refreshed.rows.last())
        assertEquals(data,next.rows)
        assertFalse(next.hasMore)
    }
    @Test fun unchangedRefreshDoesNotBlockNextPage() = runBlocking {
        suspend fun load(pages:Int)=loadTimelinePages(pages,2,null as Int?,{a,b -> a<=b}) { offset,_ -> (1..6).reversed().drop(offset).take(2) }
        assertEquals(load(2),load(2))
        assertEquals(6,load(3).rows.size)
    }
}
