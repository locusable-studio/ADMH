package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.index.IndexingStatus
import com.locusable.admh.speech.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class IndexingStatusTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "migration-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try { block(context) } finally { root.deleteRecursively() }
    }
    private suspend fun legacy(context: Context, text: String): String {
        val id = CardRepository.save(context, floatArrayOf(0.1f), text)!!
        CardRepository.update(context, id) { it.put("aiState", "ready").put("vectorEligible", false) }
        return id
    }
    private suspend fun state(context: Context) = CardRepository.indexProgress(context)
    private val vector = FloatArray(384) { if (it == 0) 1f else 0f }

    @Test fun missingModelShowsWaitingAndQueuesArchivedLegacyRecords() = runBlocking {
        isolated { context ->
            val active = legacy(context, "当前笔记")
            val archived = legacy(context, "历史笔记")
            LegacyCardFixtures.archive(context, archived)
            assertEquals(setOf(active, archived), CardRepository.pendingVectors(context).map { it.first }.toSet())
            val progress = IndexingStatus.progress(state(context), false)
            assertEquals("waiting_model", progress.phase)
            assertEquals(0, progress.completed)
            assertEquals(2, progress.total)
            assertTrue(CardRepository.indexedSearch(context, "历史", "").first.isEmpty())
        }
    }

    @Test fun restartRestoresProgressAndUpgradeReusesCompletedVectors() = runBlocking {
        isolated { context ->
            val first = legacy(context, "记录一")
            val second = legacy(context, "记录二")
            CardRepository.pendingVectors(context)
            CardRepository.saveVector(context, CardRepository.get(context, first)!!, vector)
            assertEquals(listOf(second), CardRepository.pendingVectors(context).map { it.first })
            val resumed = IndexingStatus.progress(state(context), true)
            assertEquals("running", resumed.phase)
            assertEquals(1, resumed.completed)
            assertEquals(2, resumed.total)
            assertEquals(0.5f, resumed.fraction, 0f)
            CardRepository.saveVector(context, CardRepository.get(context, second)!!, vector)
            CardRepository.pendingVectors(context)
            assertEquals("idle", IndexingStatus.progress(state(context), true).phase)
            RecordingDatabase.get(context).writableDatabase.execSQL("UPDATE index_version SET version = 'previous-app-version'")
            assertTrue(CardRepository.pendingVectors(context).isEmpty())
            assertEquals("idle", IndexingStatus.progress(state(context), true).phase)
            assertTrue(state(context).complete)
        }
    }

    @Test fun upgradeRechecksChangedContentButDoesNotReopenMigrationForEveryNewRecording() = runBlocking {
        isolated { context ->
            val first = legacy(context, "原始笔记")
            CardRepository.pendingVectors(context)
            CardRepository.saveVector(context, CardRepository.get(context, first)!!, vector)
            CardRepository.pendingVectors(context)
            val second = legacy(context, "新笔记")
            assertEquals(listOf(second), CardRepository.pendingVectors(context).map { it.first })
            assertEquals("idle", IndexingStatus.progress(state(context), true).phase)
            CardRepository.update(context, first) { it.put("text", "已修改笔记") }
            RecordingDatabase.get(context).writableDatabase.execSQL("UPDATE index_version SET version = 'previous-app-version'")
            assertEquals(setOf(first, second), CardRepository.pendingVectors(context).map { it.first }.toSet())
            assertEquals("running", IndexingStatus.progress(state(context), true).phase)
        }
    }
}
