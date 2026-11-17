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

class TopicSourceSearchTest {
    @Test fun searchFindsMatchesBeyondFirstPageAndKeepsCursorAndTopicScope() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.cacheDir, "topic-search-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
            override fun getApplicationContext() = this
        }
        try {
            val rows = (0..30).map { index ->
                MemorySegment("search-$index", "session", 1000L + index * 2, 1001L + index * 2,
                    if (index == 0 || index == 29 || index == 30) "Target content" else "other content")
            }
            rows.forEach { MemoryStore.save(context, it) }
            val batch = TopicBatch(rows, null, emptyList())
            MemoryTopics.commit(context, batch, listOf(
                TopicDraft(rows.take(30).map { it.id }, false, "first topic"),
                TopicDraft(listOf(rows.last().id), false, "second topic")))
            val topic = rows.first().id
            assertEquals(listOf(rows.first().id, rows[29].id), MemoryTopics.sources(context, topic, 25, query = "TARGET").map { it.id })
            val match = MemoryTopics.sources(context, topic, 1, query = "target").single()
            assertEquals(listOf(rows[29].id), MemoryTopics.sources(context, topic, 1, after = match, query = "target").map { it.id })
            assertTrue(MemoryTopics.sources(context, topic, 25, query = "missing").isEmpty())
            assertEquals(listOf(rows.last().id), MemoryTopics.sources(context, rows.last().id, 25, query = "target").map { it.id })
            val first = MemoryTopics.sources(context, topic, 25)
            assertEquals(25, first.size)
            assertEquals(5, MemoryTopics.sources(context, topic, 25, after = first.last()).size)
        } finally { root.deleteRecursively() }
    }
}
