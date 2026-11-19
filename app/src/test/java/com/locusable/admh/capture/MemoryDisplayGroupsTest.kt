package com.locusable.admh.capture

import com.locusable.admh.ui.memory.groupMemoryTranscripts
import com.locusable.admh.ui.memory.groupMemoryTimeline
import com.locusable.admh.ui.memory.sharesTranscriptHeader
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.MemoryTimelineEntry
import com.locusable.admh.speaker.SpeakerMatch

import org.junit.Assert.*
import org.junit.Test

class MemoryDisplayGroupsTest {
    private fun row(id: String, text: String = id, start: Long = 1000, end: Long = 5000) =
        MemorySegment(id,"session",start,end,text)

    @Test fun rawTimelineHeaderAppearsOnlyAboveTheLastRowOfEachSpeakerAndMinute() {
        val firstSpeaker = SpeakerMatch(id = "first", status = "matched")
        val secondSpeaker = SpeakerMatch(id = "second", status = "matched")
        val rows = listOf(
            row("a", start = 63_000).copy(speaker = firstSpeaker),
            row("b", start = 61_000).copy(speaker = firstSpeaker),
            row("c", start = 59_000).copy(speaker = firstSpeaker),
            row("d", start = 58_000).copy(speaker = secondSpeaker),
            row("e", start = 57_000).copy(speaker = firstSpeaker),
            row("f", start = 56_000),
            row("g", start = 55_000),
        )
        val withHeader = rows.filterIndexed { index, row ->
            !row.sharesTranscriptHeader(rows.getOrNull(index + 1))
        }
        assertEquals(listOf("b", "c", "d", "e", "f", "g"), withHeader.map { it.id })
    }

    @Test fun restoresSentenceOrderInsteadOfLexicalOrReverseOrder() {
        val rows=listOf(row("chunk:9"),row("chunk:2"),row("chunk:10"),row("chunk"))
        val result=groupMemoryTranscripts(rows).single()
        assertEquals("chunk\n\nchunk:2\n\nchunk:9\n\nchunk:10",result.text)
        assertEquals(1000L,result.startedAt)
        assertEquals(5000L,result.endedAt)
        assertEquals(4,rows.size)
    }
    @Test fun doesNotMergeIndependentRecordingsOrDifferentTimeRanges() {
        val rows=listOf(row("one"),row("two"),row("one:1",start=1001),row("one:2",end=6000))
        assertEquals(4,groupMemoryTranscripts(rows).size)
    }
    @Test fun paginationExtendsTheExistingGroupWithoutChangingItsKey() {
        val initial=groupMemoryTranscripts(listOf(row("chunk:2"),row("chunk:1"))).single()
        val extended=groupMemoryTranscripts(listOf(row("chunk:2"),row("chunk:1"),row("chunk"))).single()
        assertEquals(initial.id,extended.id)
        assertEquals("chunk\n\nchunk:1\n\nchunk:2",extended.text)
    }
    @Test fun timelineKeepsTopicBoundariesAndMergesMatchingRawSearchResults() {
        val first=row("chunk:1")
        val second=row("chunk")
        val topic=MemoryTimelineEntry("topic-t",500,topic=MemoryTopic("t","标题","摘要",500,900,1))
        val result=groupMemoryTimeline(listOf(MemoryTimelineEntry(first.id,1000,memory=first),topic,
            MemoryTimelineEntry(second.id,1000,memory=second)))
        assertEquals(2,result.size)
        assertEquals("chunk\n\nchunk:1",result.first().memory?.text)
        assertEquals(topic,result.last())
    }
}
