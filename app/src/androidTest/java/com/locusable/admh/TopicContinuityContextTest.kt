package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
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
