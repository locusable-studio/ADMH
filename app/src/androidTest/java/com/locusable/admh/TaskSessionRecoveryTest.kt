package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.ProcessingCheckpoint
import com.locusable.admh.domain.memory.MemorySegment
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskSessionRecoveryTest {
    @Test fun oversizedUnicodeHistorySurvivesCursorWindowLimit() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "large-session-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
        try {
            val text = "上下文🙂".repeat(300000)
            val journal = ProcessingCheckpoint(context, "large-history")
            journal.write(JSONArray().put(JSONObject().put("role","tool").put("content",text)))
            assertEquals(text,checkNotNull(journal.read()).getJSONObject(0).getString("content"))
            journal.complete()
            assertNull(journal.read())
        } finally { root.deleteRecursively() }
    }

    @Test fun receiptRollsBackWithBusinessWriteAndRecoversCommittedCall() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "task-session-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
            override fun getNoBackupFilesDir() = root
        }
        try {
            MemoryStore.save(context, MemorySegment("source", "session", 1000, 2000, "下午讨论项目方案。"))
            val batch = checkNotNull(MemoryStore.nextBatch(context, 3000))
            val journal = ProcessingCheckpoint(context, "cards:${batch.id}")
            journal.write(JSONArray().put(JSONObject().put("role", "assistant").put("callId", "save")
                .put("content", "{\"tool\":\"extract_memories\",\"_callId\":\"save\"}")
                .put("pending_id", "save").put("pending_command", "{\"tool\":\"extract_memories\"}")))
            val receipt = JSONObject().put("status", "committed").put("batch_id", batch.id)
                .put("tool", "extract_memories").put("call_id", "save")
            try {
                MemoryStore.commit(context, batch, emptyList()) {
                    journal.committed(this, receipt)
                    error("interrupt transaction")
                }
                fail("Expected rollback")
            } catch (_: IllegalStateException) { }
            assertEquals(batch.id, checkNotNull(MemoryStore.nextBatch(context, 3000)).id)
            assertEquals(1, checkNotNull(journal.read()).length())
            MemoryStore.commit(context, batch, emptyList()) { journal.committed(this, receipt) }
            val recovered = checkNotNull(ProcessingCheckpoint(context, "cards:${batch.id}").read())
            assertEquals(2, recovered.length())
            assertEquals("save", recovered.getJSONObject(1).getString("callId"))
            assertEquals("committed", JSONObject(recovered.getJSONObject(1).getString("content")).getString("status"))
            assertNull(MemoryStore.nextBatch(context, 3000))
            journal.complete()
            assertNull(journal.read())
        } finally { root.deleteRecursively() }
    }
}
