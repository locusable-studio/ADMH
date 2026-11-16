package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.application.intake.IntakeCommitter
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.speech.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContentIndexTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "index-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try { block(context) } finally { root.deleteRecursively() }
    }

    private suspend fun save(context: Context, text: String): String {
        val id = CardRepository.save(context, floatArrayOf(0.1f), text)!!
        CardRepository.update(context, id) { it.put("aiState", "ready") }
        return id
    }

    @Test fun persistedKeywordsLoadWithoutReadingOriginalRecords() = runBlocking {
        isolated { context ->
            val id = save(context, "护照在卧室抽屉")
            assertEquals(id, CardRepository.indexedSearch(context, "护照", "").first.single().id)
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
            CardRepository.indexedSearch(context, "passport", "")
            CardRepository.update(context, first) { it.put("text", "passport backpack") }
            val updated = CardRepository.get(context, first)!!
            val reads = mutableListOf<String>()
            ContentIndex.refresh(context) { id -> reads.add(id); assertEquals(first, id); listOf(updated) }
            assertEquals(listOf(first), reads)
            assertTrue(ContentIndex.keywordResults(context, "drawer", "").isEmpty())
            assertEquals(first, ContentIndex.keywordResults(context, "backpack", "").single().id)
            assertEquals(second, ContentIndex.keywordResults(context, "keys", "").single().id)
            LegacyCardFixtures.archive(context, first)
            assertTrue(CardRepository.indexedSearch(context, "passport", "").first.isEmpty())
            assertTrue(CardRepository.pendingVectors(context).any { it.first == first })
            CardRepository.delete(context, second)
            assertTrue(CardRepository.indexedSearch(context, "keys", "").first.isEmpty())
            assertEquals(listOf(first), CardRepository.pendingVectors(context).map { it.first })
        }
    }

    @Test fun pendingQueueSurvivesReloadDeduplicatesAndRejectsStaleCompletion() = runBlocking {
        isolated { context ->
            val id = save(context, "护照在卧室")
            val record = CardRepository.get(context, id)!!
            val initial = CardRepository.pendingVectors(context)
            assertEquals(listOf(id to ContentVectors.fingerprint(record)), initial)
            CardRepository.setColor(context, id, 8)
            assertEquals(initial, CardRepository.pendingVectors(context))
            assertEquals(initial, CardRepository.pendingVectors(context))
            val vector = FloatArray(384) { if (it == 0) 1f else 0f }
            assertTrue(CardRepository.saveVector(context, record, vector))
            assertTrue(CardRepository.pendingVectors(context).isEmpty())
            assertTrue(CardRepository.pendingVectors(context).isEmpty())
            assertEquals(id, CardRepository.indexedSearch(context, "护照", "").second.single().id)
            CardRepository.update(context, id) { it.put("text", "护照在背包") }
            val pending = CardRepository.pendingVectors(context)
            assertEquals(1, pending.size)
            assertNotEquals(initial.single().second, pending.single().second)
            assertFalse(CardRepository.saveVector(context, record, vector))
            assertEquals(pending, CardRepository.pendingVectors(context))
        }
    }

    @Test fun dirtyQueueSurvivesAndMissingIndexVersionTriggersRebuild() = runBlocking {
        isolated { context ->
            val id = save(context, "旧笔记")
            CardRepository.update(context, id) { it.put("vectorEligible", false) }
            CardRepository.indexedSearch(context, "旧笔记", "")
            CardRepository.update(context, id) { it.put("text", "新位置书房") }
            assertEquals(id, CardRepository.indexedSearch(context, "书房", "").first.single().id)
            assertEquals(listOf(id), CardRepository.pendingVectors(context).map { it.first })
            RecordingDatabase.get(context).writableDatabase.delete("index_version", null, null)
            assertEquals(id, CardRepository.indexedSearch(context, "书房", "").first.single().id)
            assertEquals(listOf(id), CardRepository.pendingVectors(context).map { it.first })
        }
    }

    @Test fun splitCardsReplaceSourceAndRemainIndependentInIndex() = runBlocking {
        isolated { context ->
            val id = save(context, "passport，keys")
            CardRepository.indexedSearch(context, "passport", "")
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            fun draft(text: String) = JSONObject().put("text", text).put("category", "note")
            IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, listOf(draft("passport，"), draft("keys")))
            assertEquals("$id-c0", CardRepository.indexedSearch(context, "passport", "").first.single().id)
            assertEquals(2, CardRepository.pendingVectors(context).size)
            CardRepository.delete(context, "$id-c0")
            assertTrue(CardRepository.indexedSearch(context, "passport", "").first.isEmpty())
            assertEquals("$id-c1", CardRepository.indexedSearch(context, "keys", "").first.single().id)
            assertEquals(listOf("$id-c1"), CardRepository.pendingVectors(context).map { it.first })
        }
    }
}
