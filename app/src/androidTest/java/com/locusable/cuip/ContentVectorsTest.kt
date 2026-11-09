package com.locusable.cuip

import com.locusable.cuip.data.RecordingStore

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ContentVectorsTest {
    @Test fun vectorsPersistWithoutChangingRecordRevisionAndRejectStaleContent() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "vectors-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try {
            val id = RecordingStore.save(context, floatArrayOf(0.1f), "钥匙放在玄关抽屉")!!
            val original = RecordingStore.get(context, id)!!
            val vector = FloatArray(384) { if (it == 0) 1f else 0f }
            assertTrue(RecordingStore.saveVector(context, original, vector))
            assertArrayEquals(vector, ContentVectors.read(RecordingStore.get(context, id)!!), 0f)
            assertEquals(original.revision, RecordingStore.get(context, id)!!.revision)
            RecordingStore.setColor(context, id, 3)
            assertNotNull(ContentVectors.read(RecordingStore.get(context, id)!!))
            RecordingStore.update(context, id) { it.put("text", "钥匙放在背包里") }
            assertNull(ContentVectors.read(RecordingStore.get(context, id)!!))
            assertFalse(RecordingStore.saveVector(context, original, vector))
            val updated = RecordingStore.get(context, id)!!
            assertTrue(RecordingStore.saveVector(context, updated, vector))
            RecordingStore.archive(context, id)
            assertNotNull(ContentVectors.read(RecordingStore.get(context, id)!!))
            RecordingStore.delete(context, id)
            assertFalse(File(root, "recordings/$id.vector").exists())
            assertFalse(RecordingStore.saveVector(context, updated, vector))
        } finally { root.deleteRecursively() }
    }

    @Test fun realModelIncludesContentBeyondFirstTokenWindow() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = com.locusable.cuip.symbols.EmbeddingModelStore.get(context)
        org.junit.Assume.assumeTrue(store.state.value == com.locusable.cuip.symbols.EmbeddingModelState.Ready)
        val prefix = "今天整理了书桌上的文件和书籍。".repeat(8)
        val first = com.locusable.cuip.symbols.SymbolMatcher.embedContent(context, prefix + "明天上午去医院复查，需要携带证件。".repeat(12))!!
        val second = com.locusable.cuip.symbols.SymbolMatcher.embedContent(context, prefix + "汽车停在地下停车场，钥匙放在玄关。".repeat(12))!!
        assertEquals(384, first.size)
        assertEquals(1.0, first.sumOf { it.toDouble() * it }, 0.0001)
        val similarity = first.indices.sumOf { first[it].toDouble() * second[it] }
        assertTrue("Tail content must affect vector: $similarity", similarity < 0.98)
    }

    @Test fun fingerprintTracksExtractedContentButNotPresentation() {
        val record = SavedRecording("1-a", File("1-a.wav"), "原始内容", 1)
        val hash = ContentVectors.fingerprint(record)
        assertEquals(hash, ContentVectors.fingerprint(record.copy(colorIndex = 2, archived = true, revision = 4)))
        assertNotEquals(hash, ContentVectors.fingerprint(record.copy(reminderText = "取快递")))
        assertNotEquals(hash, ContentVectors.fingerprint(record.copy(reminderAt = 123456789)))
        assertNotEquals(hash, ContentVectors.fingerprint(record.copy(items = listOf(ItemLocation("钥匙", "桌上")))))
        val ledger = record.copy(category = "ledger", ledgerEntry = LedgerEntry("35", "expense"))
        assertNotEquals(hash, ContentVectors.fingerprint(ledger))
        assertNotEquals(ContentVectors.fingerprint(ledger), ContentVectors.fingerprint(ledger.copy(ledgerEntry = LedgerEntry("35", "income"))))
        assertNotEquals(ContentVectors.fingerprint(ledger), ContentVectors.fingerprint(ledger.copy(ledgerEntry = LedgerEntry("36", "expense"))))
    }
}
