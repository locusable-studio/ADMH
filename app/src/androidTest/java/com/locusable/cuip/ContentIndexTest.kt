package com.locusable.cuip

import com.locusable.cuip.data.ContentIndex

import com.locusable.cuip.data.RecordingStore

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.*
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ContentIndexTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "index-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try { block(context) } finally { root.deleteRecursively() }
    }

    private suspend fun save(context: Context, text: String): String {
        val id = RecordingStore.save(context, floatArrayOf(0.1f), text)!!
        RecordingStore.update(context, id) { it.put("aiState", "ready") }
        return id
    }

    @Test fun persistedKeywordsLoadWithoutReadingOriginalRecords() = runBlocking {
        isolated { context ->
            val id = save(context, "护照在卧室抽屉")
            assertEquals(id, RecordingStore.indexedSearch(context, "护照", "").first.single().id)
            var reads = 0
            ContentIndex.refresh(context) { reads++; error("索引有效时不应读取原始记录") }
            assertEquals(0, reads)
            assertEquals(id, ContentIndex.keywordResults(context, "护照", "").single().id)
            assertEquals(id, ContentIndex.keywordResults(context, "照", "").single().id)
        }
    }

    @Test fun editsArchiveAndDeleteRefreshOnlyAffectedSources() = runBlocking {
        isolated { context ->
            val first = save(context, "passport drawer")
            val second = save(context, "keys kitchen")
            RecordingStore.indexedSearch(context, "passport", "")
            RecordingStore.update(context, first) { it.put("text", "passport backpack") }
            val updated = RecordingStore.get(context, first)!!
            val reads = mutableListOf<String>()
            ContentIndex.refresh(context) { id -> reads.add(id); assertEquals(first, id); listOf(updated) }
            assertEquals(listOf(first), reads)
            assertTrue(ContentIndex.keywordResults(context, "drawer", "").isEmpty())
            assertEquals(first, ContentIndex.keywordResults(context, "backpack", "").single().id)
            assertEquals(second, ContentIndex.keywordResults(context, "keys", "").single().id)
            RecordingStore.archive(context, first)
            assertTrue(RecordingStore.indexedSearch(context, "passport", "").first.isEmpty())
            assertTrue(RecordingStore.pendingVectors(context).any { it.first == first })
            RecordingStore.delete(context, second)
            assertTrue(RecordingStore.indexedSearch(context, "keys", "").first.isEmpty())
            assertEquals(listOf(first), RecordingStore.pendingVectors(context).map { it.first })
        }
    }

    @Test fun pendingQueueSurvivesReloadDeduplicatesAndRejectsStaleCompletion() = runBlocking {
        isolated { context ->
            val id = save(context, "护照在卧室")
            val record = RecordingStore.get(context, id)!!
            val initial = RecordingStore.pendingVectors(context)
            assertEquals(listOf(id to ContentVectors.fingerprint(record)), initial)
            RecordingStore.setColor(context, id, 8)
            assertEquals(initial, RecordingStore.pendingVectors(context))
            assertEquals(initial, RecordingStore.pendingVectors(context))
            val vector = FloatArray(384) { if (it == 0) 1f else 0f }
            assertTrue(RecordingStore.saveVector(context, record, vector))
            assertTrue(RecordingStore.pendingVectors(context).isEmpty())
            assertTrue(RecordingStore.pendingVectors(context).isEmpty())
            assertEquals(id, RecordingStore.indexedSearch(context, "护照", "").second.single().id)
            RecordingStore.update(context, id) { it.put("text", "护照在背包") }
            val pending = RecordingStore.pendingVectors(context)
            assertEquals(1, pending.size)
            assertNotEquals(initial.single().second, pending.single().second)
            assertFalse(RecordingStore.saveVector(context, record, vector))
            assertEquals(pending, RecordingStore.pendingVectors(context))
        }
    }

    @Test fun dirtyQueueSurvivesAndMissingIndexVersionTriggersRebuild() = runBlocking {
        isolated { context ->
            val id = save(context, "旧笔记")
            RecordingStore.update(context, id) { it.put("vectorEligible", false) }
            RecordingStore.indexedSearch(context, "旧笔记", "")
            RecordingStore.update(context, id) { it.put("text", "新位置书房") }
            assertEquals(id, RecordingStore.indexedSearch(context, "书房", "").first.single().id)
            assertEquals(listOf(id), RecordingStore.pendingVectors(context).map { it.first })
            com.locusable.cuip.data.RecordingDatabase.get(context).writableDatabase.delete("index_version", null, null)
            assertEquals(id, RecordingStore.indexedSearch(context, "书房", "").first.single().id)
            assertEquals(listOf(id), RecordingStore.pendingVectors(context).map { it.first })
        }
    }

    @Test fun splitCardsReplaceSourceAndRemainIndependentInIndex() = runBlocking {
        isolated { context ->
            val id = save(context, "passport，keys")
            RecordingStore.indexedSearch(context, "passport", "")
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            fun draft(text: String) = JSONObject().put("text", text).put("category", "note")
            RecordingStore.commitIntake(context, RecordingStore.get(context, id)!!, listOf(draft("passport，"), draft("keys")))
            assertEquals("$id-c0", RecordingStore.indexedSearch(context, "passport", "").first.single().id)
            assertEquals(2, RecordingStore.pendingVectors(context).size)
            RecordingStore.delete(context, "$id-c0")
            assertTrue(RecordingStore.indexedSearch(context, "passport", "").first.isEmpty())
            assertEquals("$id-c1", RecordingStore.indexedSearch(context, "keys", "").first.single().id)
            assertEquals(listOf("$id-c1"), RecordingStore.pendingVectors(context).map { it.first })
        }
    }
}
