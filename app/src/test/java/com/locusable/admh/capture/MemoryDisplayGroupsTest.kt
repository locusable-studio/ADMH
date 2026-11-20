package com.locusable.admh.capture

import com.locusable.admh.ui.memory.groupMemoryTranscripts
import com.locusable.admh.ui.memory.groupMemoryTimeline
import com.locusable.admh.ui.memory.groupTranscriptTurns
import com.locusable.admh.speaker.SpeakerMatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.MemoryTimelineEntry

import org.junit.Assert.*
import org.junit.Test

class MemoryDisplayGroupsTest {
    private fun row(id: String, text: String = id, start: Long = 1000, end: Long = 5000) =
        MemorySegment(id,"session",start,end,text)

    @Test fun joinsOnlyAdjacentIdentifiedSpeechInEitherTimelineOrder() {
        val speaker = SpeakerMatch(id = "one", status = "matched")
        val first = row("a", start = 55_000, end = 59_000).copy(speaker = speaker)
        val continuation = row("b", start = 62_000, end = 64_000).copy(speaker = speaker)
        val afterPause = row("c", start = 95_000, end = 96_000).copy(speaker = speaker)
        val other = row("d", start = 97_000, end = 98_000).copy(speaker = speaker.copy(id = "two"))
        val resumed = row("e", start = 99_000, end = 100_000).copy(speaker = speaker)
        val newSession = resumed.copy(id = "f", sessionId = "new", startedAt = 101_000, endedAt = 102_000)
        val unknown = row("g", start = 103_000, end = 104_000)
        val anotherUnknown = unknown.copy(id = "h", startedAt = 105_000, endedAt = 106_000)
        val expected = listOf(listOf(first, continuation), listOf(afterPause), listOf(other),
            listOf(resumed), listOf(newSession), listOf(unknown), listOf(anotherUnknown))
        val rows = expected.flatten()
        assertEquals(expected, groupTranscriptTurns(rows) { it })
        assertEquals(expected.asReversed().map { it.asReversed() },
            groupTranscriptTurns(rows.asReversed()) { it })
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
