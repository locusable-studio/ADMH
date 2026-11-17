package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.domain.memory.validateTopicDrafts

import org.junit.Assert.*
import org.junit.Test

class MemoryTopicsTest {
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
    @Test fun rejectsContinuationWithoutPreviousTopicOrAcrossDays() {
        rejects(batch.copy(previous=null),draft("a","b","c",continues=true))
        val later=batch.copy(memories=batch.memories.map { it.copy(startedAt=it.startedAt+86_400_000L,endedAt=it.endedAt+86_400_000L) })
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

    @Test fun timeGapAloneDoesNotPreventContinuation() {
        for (gap in listOf(299_999L, 300_000L, 17*60_000L, 3*60*60_000L)) {
            val later = batch.copy(memories = listOf(row("a", previous.endedAt + gap)))
            validateTopicDrafts(later, listOf(draft("a", continues = true)))
        }
    }

    @Test fun modelCanKeepSparseSourcesTogetherOrSplitRealEvents() {
        val a = row("a", 1000)
        val b = row("b", a.endedAt + 3*60*60_000L)
        val sparse = TopicBatch(listOf(a, b), null, emptyList())
        validateTopicDrafts(sparse, listOf(draft("a", "b")))
        validateTopicDrafts(sparse, listOf(draft("a"), draft("b")))
        rejects(TopicBatch(listOf(a,b.copy(startedAt=b.startedAt+86_400_000L,endedAt=b.endedAt+86_400_000L)),null,emptyList()),draft("a","b"))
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
    @Test fun mergesAdjacentOtherGroupsAndContinuesPreviousOtherAcrossBatches() {
        val otherBatch = batch.copy(previous = previous.copy(isOther = true))
        val result = com.locusable.admh.application.memory.mergeOtherTopicDrafts(otherBatch,
            listOf(TopicDraft(listOf("a"), false, true), TopicDraft(listOf("b", "c"), false, true)))
        assertEquals(listOf(TopicDraft(listOf("a", "b", "c"), true, true)), result)
    }

    @Test fun otherGroupsNeverMergeAcrossImportantTopics() {
        val drafts = listOf(TopicDraft(listOf("a"), false, true),
            TopicDraft(listOf("b"), false, false), TopicDraft(listOf("c"), false, true))
        assertEquals(drafts, com.locusable.admh.application.memory.mergeOtherTopicDrafts(batch, drafts))
    }

    @Test fun continuationCannotChangeTopicKind() {
        rejects(drafts = arrayOf(TopicDraft(listOf("a", "b", "c"), true, true)))
    }

    @Test fun otherGroupsDoNotContinueAcrossDays() {
        val later = batch.copy(previous = previous.copy(isOther = true), memories = batch.memories.map {
            it.copy(startedAt = it.startedAt + 86_400_000L, endedAt = it.endedAt + 86_400_000L)
        })
        val drafts = listOf(TopicDraft(listOf("a", "b", "c"), false, true))
        assertEquals(drafts, com.locusable.admh.application.memory.mergeOtherTopicDrafts(later, drafts))
    }
}
