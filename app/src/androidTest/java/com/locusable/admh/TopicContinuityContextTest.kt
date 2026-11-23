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

    @Test fun dissolvedReviewPreservesOriginalsAndSkipsRegroupingOnRetry() = runBlocking {
        withContext { context ->
            val row = MemorySegment("fragment", "session", 1000, 2000, "原文")
            MemoryStore.save(context, row)
            MemoryTopics.commit(context, TopicBatch(listOf(row), null, emptyList(), endsAtSilence = true),
                listOf(TopicDraft(listOf(row.id), false, "主题")))
            val batch = checkNotNull(ClosedTopicSummaries.next(context))
            repeat(2) { ClosedTopicSummaries.commit(context, batch, TopicReview.Dissolve) }
            assertNull(ClosedTopicSummaries.next(context))
            assertNull(MemoryTopics.next(context, 3000))
            assertEquals(listOf(row.id), MemoryTopics.timeline(context).map { it.memory?.id })
        }
    }

    @Test fun ungroupedTailJoinsNextBatchUntilSilenceClosesIt() = runBlocking {
        withContext { context ->
            val first = MemorySegment("first", "session", 1000, 1500, "先前讨论")
            val tail = MemorySegment("tail", "session", 2000, 2500, "新的问题")
            val next = MemorySegment("next", "session", 4000, 4500, "后续回应")
            MemoryStore.saveSegments(context, listOf(first, tail))
            val initial = checkNotNull(MemoryTopics.next(context, 3000))
            MemoryTopics.commit(context, initial, listOf(TopicDraft(listOf(first.id), false, "先前讨论")), tail.id)

            val unchanged = checkNotNull(MemoryTopics.next(context, 3500))
            assertEquals(MemoryTopics.TailReuse.WAITING, MemoryTopics.reuseDeferredTail(context, unchanged))

            MemoryStore.save(context, next)
            val followup = checkNotNull(MemoryTopics.next(context, 5000))
            assertEquals(listOf(tail.id, next.id), followup.memories.map { it.id })
            assertNull(MemoryTopics.reuseDeferredTail(context, followup))
            MemoryTopics.commit(context, followup, emptyList(), tail.id)

            val silentCutoff = next.endedAt + TOPIC_SILENCE_MILLIS
            val silent = checkNotNull(MemoryTopics.next(context, silentCutoff))
            assertTrue(silent.endsAtSilence)
            assertEquals(MemoryTopics.TailReuse.FINALIZED, MemoryTopics.reuseDeferredTail(context, silent))
            assertNull(MemoryTopics.next(context, silentCutoff))
        }
    }

    @Test fun deferredTailFinalizesAtMidnightBeforeSilence() = runBlocking {
        withContext { context ->
            val day = MemoryCardBatch.day(System.currentTimeMillis())
            val midnight = day.end
            val raw = MemorySegment("tail", "session", midnight - 2000, midnight - 1000, "零散原文")
            MemoryStore.save(context, raw)
            val first = checkNotNull(MemoryTopics.next(context, raw.endedAt))
            MemoryTopics.commit(context, first, emptyList(), raw.id)

            val crossed = checkNotNull(MemoryTopics.next(context, midnight))
            assertFalse(crossed.endsAtSilence)
            assertEquals(MemoryTopics.TailReuse.FINALIZED, MemoryTopics.reuseDeferredTail(context, crossed))
            assertNull(MemoryTopics.next(context, midnight))
        }
    }

    @Test fun firstFullBatchCarriesOnlyTheUnfinishedQuestion() = runBlocking {
        withContext { context ->
            val start = MemoryCardBatch.day(System.currentTimeMillis()).start
            val rows = (0..250).map { i ->
                MemorySegment("m$i", "session", start + i * 1000, start + i * 1000 + 500, "原文")
            }
            MemoryStore.saveSegments(context, rows)
            val cutoff = rows.last().endedAt
            val first = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(250, first.memories.size)
            MemoryTopics.commit(context, first, emptyList(), rows[249].id)
            val next = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(rows.takeLast(2).map { it.id }, next.memories.map { it.id })
            MemoryTopics.commit(context, next, emptyList())
            assertNull(MemoryTopics.next(context, cutoff))
        }
    }

    @Test fun fullDeferredTailMakesRoomForNewInput() = runBlocking {
        withContext { context ->
            val start = MemoryCardBatch.day(System.currentTimeMillis()).start + 3_600_000L
            val rows = (0..250).map { index ->
                val time = start + index * 1000L
                MemorySegment("m$index", "session", time, time + 1000, "原文")
            }
            MemoryStore.saveSegments(context, rows.dropLast(1))
            val first = checkNotNull(MemoryTopics.next(context, rows[249].endedAt))
            MemoryTopics.commit(context, first, emptyList(), rows.first().id)
            MemoryStore.save(context, rows.last())

            val cutoff = rows.last().endedAt
            val full = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(MemoryTopics.TailReuse.MADE_ROOM, MemoryTopics.reuseDeferredTail(context, full))
            val followup = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(rows.drop(1).map { it.id }, followup.memories.map { it.id })
            assertNull(MemoryTopics.reuseDeferredTail(context, followup))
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
            val next = SUMMARY_BATCH_MAX_ROWS + 2
            val rows = (0..next).map {
                MemorySegment("m$it", "session", 1000L + it, 2000L + it, "原文$it")
            }
            rows.forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(rows.dropLast(1), null, emptyList()),
                listOf(TopicDraft(listOf("m0"), false, "A")))
            val batch = checkNotNull(MemoryTopics.next(context, 4000))
            assertEquals("m0", batch.previous?.id)
            assertFalse(batch.interveningComplete)
            assertEquals("m1", batch.interveningContext.first().id)
            assertEquals("m${next - 1}", batch.interveningContext.last().id)
            assertEquals(listOf("m$next"), batch.memories.map { it.id })
        }
    }
}
