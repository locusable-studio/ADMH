package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.domain.memory.validateTopicDrafts
import com.locusable.admh.domain.memory.TOPIC_GAP_MILLIS

import org.junit.Assert.*
import org.junit.Test

class MemoryTopicsTest {
    @Test fun permitsStandaloneBatchAndMixedDecisionsWithoutSkippingSources() {
        validateTopicDrafts(batch, listOf(TopicDraft(listOf("a","b","c"), false, true)))
        validateTopicDrafts(batch, listOf(draft("a", continues=true),
            TopicDraft(listOf("b"), false, true), draft("c")))
        rejects(drafts=arrayOf(TopicDraft(listOf("a"), true, true),draft("b","c")))
        rejects(drafts=arrayOf(TopicDraft(listOf("a"), false, true),draft("b","c",continues=true)))
    }
    private fun row(id: String, at: Long) = MemorySegment(id,"session",at,at+100,"原文$id")
    private val previous=MemoryTopic("last","已有主题","摘要",100,900,1)
    private val batch=TopicBatch(listOf(row("a",1000),row("b",2000),row("c",3000)),previous,emptyList())
    private fun draft(vararg ids: String, continues: Boolean=false)=TopicDraft(ids.toList(),continues)
    private fun rejects(batch: TopicBatch=this.batch, vararg drafts: TopicDraft) {
        assertThrows(IllegalArgumentException::class.java) { validateTopicDrafts(batch,drafts.toList()) }
    }
    @Test fun permitsContinuingLastTopicThenCreatingNewTopics() {
        validateTopicDrafts(batch,listOf(draft("a",continues=true),draft("b","c")))
    }
    @Test fun permitsEntireBatchAsNewTopic() {
        validateTopicDrafts(batch,listOf(draft("a","b","c")))
    }
    @Test fun rejectsReturningToOldTopicAfterNewTopic() {
        rejects(drafts=arrayOf(draft("a"),draft("b","c",continues=true)))
    }
    @Test fun rejectsCrossingChronologicalSources() {
        rejects(drafts=arrayOf(draft("a","c"),draft("b")))
    }
    @Test fun rejectsDuplicatesMissingAndInventedSources() {
        rejects(drafts=arrayOf(draft("a","a","b","c")))
        rejects(drafts=arrayOf(draft("a","c")))
        rejects(drafts=arrayOf(draft("a","b","invented")))
    }
    @Test fun rejectsContinuationWithoutPreviousTopicOrAcrossLongGap() {
        rejects(batch.copy(previous=null),draft("a","b","c",continues=true))
        val later=batch.copy(memories=batch.memories.map { it.copy(startedAt=it.startedAt+TOPIC_GAP_MILLIS) })
        rejects(later,draft("a","b","c",continues=true))
    }
    @Test fun lateTranscriptsCannotReopenHistory() {
        rejects(batch.copy(previous=previous.copy(endedAt=2500)),draft("a","b","c",continues=true))
    }
    @Test fun rejectsEmptyGroups() {
        rejects(drafts=emptyArray())
        rejects(drafts=arrayOf(draft(),draft("a","b","c")))
    }    @Test fun closedTopicCannotBeContinued() {
        rejects(batch.copy(previous=previous.copy(closed=true)),draft("a","b","c",continues=true))
    }

    @Test fun gapJustBelowFiveMinutesCanContinueButBoundaryCannot() {
        fun afterGap(gap: Long) = batch.copy(memories = listOf(row("a", previous.endedAt + gap)))
        validateTopicDrafts(afterGap(TOPIC_GAP_MILLIS - 1), listOf(draft("a", continues = true)))
        rejects(afterGap(TOPIC_GAP_MILLIS), draft("a", continues = true))
    }

    @Test fun modelCannotMergeAcrossFiveMinuteGapInsideBatch() {
        val a = row("a", 1000)
        val b = row("b", a.endedAt + TOPIC_GAP_MILLIS)
        val separated = TopicBatch(listOf(a, b), null, emptyList())
        rejects(separated, draft("a", "b"))
        validateTopicDrafts(separated, listOf(draft("a"), draft("b")))
    }

    @Test fun sameRecordingSplitAcrossBatchesCanContinue() {
        val priorSource = MemorySegment("chunk:1", "s", 1000, 61000, "同一录音第一句")
        val nextSource = priorSource.copy(id = "chunk:2", text = "同一录音第二句")
        val open = previous.copy(startedAt = 1000, endedAt = 61000)
        validateTopicDrafts(TopicBatch(listOf(nextSource), open, listOf(priorSource)),
            listOf(draft("chunk:2", continues = true)))
    }

    @Test fun overlappingShortRowDoesNotCreateAnArtificialGap() {
        val long = MemorySegment("a", "s", 1000, 601000, "连续录音")
        val short = MemorySegment("b", "s", 2000, 3000, "附和")
        val next = MemorySegment("c", "s", 601000, 602000, "继续")
        validateTopicDrafts(TopicBatch(listOf(long, short, next), null, emptyList()),
            listOf(draft("a", "b", "c")))
    }

}
