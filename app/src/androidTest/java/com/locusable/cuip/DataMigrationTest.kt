package com.locusable.cuip

import com.locusable.cuip.data.RecordingStore

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class DataMigrationTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "migration-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try { block(context) } finally { root.deleteRecursively() }
    }
    private suspend fun legacy(context: Context, text: String): String {
        val id = RecordingStore.save(context, floatArrayOf(0.1f), text)!!
        RecordingStore.update(context, id) { it.put("aiState", "ready").put("vectorEligible", false) }
        return id
    }
    private suspend fun state(context: Context) = RecordingStore.indexProgress(context)
    private val vector = FloatArray(384) { if (it == 0) 1f else 0f }

    @Test fun missingModelShowsWaitingAndQueuesArchivedLegacyRecords() = runBlocking {
        isolated { context ->
            val active = legacy(context, "当前笔记")
            val archived = legacy(context, "历史笔记")
            RecordingStore.archive(context, archived)
            assertEquals(setOf(active, archived), RecordingStore.pendingVectors(context).map { it.first }.toSet())
            val progress = DataMigration.progress(state(context), false)
            assertEquals("waiting_model", progress.phase)
            assertEquals(0, progress.completed)
            assertEquals(2, progress.total)
            assertTrue(RecordingStore.indexedSearch(context, "历史", "").first.isEmpty())
        }
    }

    @Test fun restartRestoresProgressAndUpgradeReusesCompletedVectors() = runBlocking {
        isolated { context ->
            val first = legacy(context, "记录一")
            val second = legacy(context, "记录二")
            RecordingStore.pendingVectors(context)
            RecordingStore.saveVector(context, RecordingStore.get(context, first)!!, vector)
            assertEquals(listOf(second), RecordingStore.pendingVectors(context).map { it.first })
            val resumed = DataMigration.progress(state(context), true)
            assertEquals("running", resumed.phase)
            assertEquals(1, resumed.completed)
            assertEquals(2, resumed.total)
            assertEquals(0.5f, resumed.fraction, 0f)
            RecordingStore.saveVector(context, RecordingStore.get(context, second)!!, vector)
            RecordingStore.pendingVectors(context)
            assertEquals("idle", DataMigration.progress(state(context), true).phase)
            com.locusable.cuip.data.RecordingDatabase.get(context).writableDatabase.execSQL("UPDATE index_version SET version = 'previous-app-version'")
            assertTrue(RecordingStore.pendingVectors(context).isEmpty())
            assertEquals("idle", DataMigration.progress(state(context), true).phase)
            assertTrue(state(context).complete)
        }
    }

    @Test fun upgradeRechecksChangedContentButDoesNotReopenMigrationForEveryNewRecording() = runBlocking {
        isolated { context ->
            val first = legacy(context, "原始笔记")
            RecordingStore.pendingVectors(context)
            RecordingStore.saveVector(context, RecordingStore.get(context, first)!!, vector)
            RecordingStore.pendingVectors(context)
            val second = legacy(context, "新笔记")
            assertEquals(listOf(second), RecordingStore.pendingVectors(context).map { it.first })
            assertEquals("idle", DataMigration.progress(state(context), true).phase)
            RecordingStore.update(context, first) { it.put("text", "已修改笔记") }
            com.locusable.cuip.data.RecordingDatabase.get(context).writableDatabase.execSQL("UPDATE index_version SET version = 'previous-app-version'")
            assertEquals(setOf(first, second), RecordingStore.pendingVectors(context).map { it.first }.toSet())
            assertEquals("running", DataMigration.progress(state(context), true).phase)
        }
    }
}
