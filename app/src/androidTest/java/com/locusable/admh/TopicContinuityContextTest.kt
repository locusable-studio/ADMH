package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.domain.memory.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class TopicContinuityContextTest {
    private suspend fun withContext(block: suspend (Context) -> Unit) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.cacheDir, "topic-continuity-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
        try { block(context) } finally { root.deleteRecursively() }
    }

    @Test fun closedTopicWithinBudgetIsSummarizedOnceWithAllSources() = runBlocking {
        withContext { context ->
            val rows = (0 until 90).map { index ->
                val start = 1000L + index * 1000
                MemorySegment("source-$index", "session", start, start + 1000, "原文 $index")
            }
            for (row in rows) MemoryStore.save(context, row)
            MemoryTopics.commit(context, TopicBatch(rows, null, emptyList(), endsAtSilence = true),
                listOf(TopicDraft(rows.map { it.id }, false, "主题")))

            val batch = checkNotNull(ClosedTopicSummaries.next(context))
            assertTrue(batch.last)
            assertNull(batch.previous)
            assertEquals(rows.map { it.id }, batch.rows.map { it.id })
            ClosedTopicSummaries.commit(context, batch, TopicText("主题", "总结"))
            assertNull(ClosedTopicSummaries.next(context))
        }
    }

    @Test fun closesAtSilenceAfterFullBatchAndKeepsTheNextDialogue() = runBlocking {
        withContext { context ->
            val start = MemoryCardBatch.day(System.currentTimeMillis()).start + 3_600_000L
            val rows = (0 until 251).map { index ->
                val time = start + index * 1000L
                MemorySegment("m$index", "session", time, time + 1000, "原文")
            }
            val after = rows.last().copy(id = "after",
                startedAt = rows.last().endedAt + TOPIC_SILENCE_MILLIS,
                endedAt = rows.last().endedAt + TOPIC_SILENCE_MILLIS + 1000)
            (rows + after).forEach { MemoryStore.save(context, it) }
            val first = checkNotNull(MemoryTopics.next(context, after.endedAt))
            assertEquals(250, first.memories.size)
            assertFalse(first.endsAtSilence)
            MemoryTopics.commit(context, first, listOf(TopicDraft(first.memories.map { it.id }, false, "A")))

            val second = checkNotNull(MemoryTopics.next(context, after.endedAt))
            assertEquals(listOf("m250"), second.memories.map { it.id })
            assertEquals("m0", second.previous?.id)
            assertTrue(second.endsAtSilence)
            MemoryTopics.commit(context, second, listOf(TopicDraft(listOf("m250"), true, "A")))

            val next = checkNotNull(MemoryTopics.next(context, after.endedAt))
            assertEquals(listOf("after"), next.memories.map { it.id })
            assertNull(next.previous)
        }
    }

    @Test fun unrelatedDialogueDoesNotResetTopicIdleTime() = runBlocking {
        withContext { context ->
            val start = MemoryCardBatch.day(System.currentTimeMillis()).start + 3_600_000L
            val topic = MemorySegment("topic", "session", start, start + 1_000L, "主题")
            val deadline = topic.endedAt + TOPIC_SILENCE_MILLIS
            val unrelated = MemorySegment("unrelated", "session", deadline - 10_000L, deadline + 1_000L, "零散对话")
            listOf(topic, unrelated).forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(listOf(topic), null, emptyList()),
                listOf(TopicDraft(listOf(topic.id), false, "主题")))

            MemoryTopics.closeIdleTopics(context, deadline)
            assertEquals(topic.id, MemoryTopics.next(context, unrelated.endedAt)?.previous?.id)

            val batch = checkNotNull(MemoryTopics.next(context, unrelated.endedAt))
            val late = unrelated.copy(id = "late", startedAt = deadline, endedAt = deadline + 1_000L)
            assertTrue(runCatching {
                validateTopicDrafts(batch.copy(memories = batch.memories + late),
                    listOf(TopicDraft(listOf(late.id), true, "主题")))
            }.exceptionOrNull() is IllegalArgumentException)
            MemoryTopics.commit(context, batch, emptyList())
            MemoryTopics.closeIdleTopics(context, unrelated.endedAt)
            val after = unrelated.copy(id = "after", startedAt = unrelated.endedAt, endedAt = unrelated.endedAt + 1_000L)
            MemoryStore.save(context, after)
            assertNull(checkNotNull(MemoryTopics.next(context, after.endedAt)).previous)
        }
    }

    @Test fun includesSkippedDiscussionEvenWhenTimestampsMatch() = runBlocking {
        withContext { context ->
            val rows = listOf("a", "b1", "b2", "a2").map {
                MemorySegment(it, "session", 1000, 2000, "原文$it")
            }
            rows.forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(rows.take(3), null, emptyList()),
                listOf(TopicDraft(listOf("a"), false, "A")))
            val batch = checkNotNull(MemoryTopics.next(context, 3000))
            assertEquals("a", batch.previous?.id)
            assertEquals(listOf("b1", "b2"), batch.interveningContext.map { it.id })
            assertEquals(listOf("a2"), batch.memories.map { it.id })
        }
    }

    @Test fun limitsInterveningEvidenceWithoutForcingANewTopic() = runBlocking {
        withContext { context ->
            val rows = (0..102).map {
                MemorySegment("m$it", "session", 1000L + it, 2000L + it, "原文$it")
            }
            rows.forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(rows.take(102), null, emptyList()),
                listOf(TopicDraft(listOf("m0"), false, "A")))
            val batch = checkNotNull(MemoryTopics.next(context, 4000))
            assertEquals("m0", batch.previous?.id)
            assertFalse(batch.interveningComplete)
            assertEquals("m1", batch.interveningContext.first().id)
            assertEquals("m101", batch.interveningContext.last().id)
            assertEquals(listOf("m102"), batch.memories.map { it.id })
        }
    }
}
