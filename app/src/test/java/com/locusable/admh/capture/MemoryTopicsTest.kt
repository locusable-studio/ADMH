package com.locusable.admh.capture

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

}
