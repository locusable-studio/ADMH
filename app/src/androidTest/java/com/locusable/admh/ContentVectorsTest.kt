package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.ItemLocation
import com.locusable.admh.domain.card.LedgerEntry
import com.locusable.admh.speech.*
import com.locusable.admh.symbols.EmbeddingModelState
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.symbols.SymbolMatcher
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ContentVectorsTest {
    @Test fun vectorsPersistWithoutChangingRecordRevisionAndRejectStaleContent() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "vectors-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        try {
            val id = CardRepository.save(context, floatArrayOf(0.1f), "钥匙放在玄关抽屉")!!
            val original = CardRepository.get(context, id)!!
            val vector = FloatArray(384) { if (it == 0) 1f else 0f }
            assertTrue(CardRepository.saveVector(context, original, vector))
            assertArrayEquals(vector, ContentVectors.read(CardRepository.get(context, id)!!), 0f)
            assertEquals(original.revision, CardRepository.get(context, id)!!.revision)
            CardRepository.update(context, id) {}
            assertNotNull(ContentVectors.read(CardRepository.get(context, id)!!))
            CardRepository.update(context, id) { it.put("text", "钥匙放在背包里") }
            assertNull(ContentVectors.read(CardRepository.get(context, id)!!))
            assertFalse(CardRepository.saveVector(context, original, vector))
            val updated = CardRepository.get(context, id)!!
            assertTrue(CardRepository.saveVector(context, updated, vector))
            LegacyCardFixtures.archive(context, id)
            assertNotNull(ContentVectors.read(CardRepository.get(context, id)!!))
            val vectorFile = File(updated.audio.parentFile, "$id.vector")
            assertTrue("The current vector must exist before deletion", vectorFile.exists())
            CardRepository.delete(context, id)
            assertNull(CardRepository.get(context, id))
            assertFalse(vectorFile.exists())
            assertFalse(CardRepository.saveVector(context, updated, vector))
        } finally { root.deleteRecursively() }
    }

    @Test fun realModelIncludesContentBeyondFirstTokenWindow() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = EmbeddingModelStore.get(context)
        org.junit.Assume.assumeTrue(store.state.value == EmbeddingModelState.Ready)
        val prefix = "今天整理了书桌上的文件和书籍。".repeat(8)
        val first = SymbolMatcher.embedContent(context, prefix + "明天上午去医院复查，需要携带证件。".repeat(12))!!
        val second = SymbolMatcher.embedContent(context, prefix + "汽车停在地下停车场，钥匙放在玄关。".repeat(12))!!
        assertEquals(384, first.size)
        assertEquals(1.0, first.sumOf { it.toDouble() * it }, 0.0001)
        val similarity = first.indices.sumOf { first[it].toDouble() * second[it] }
        assertTrue("Tail content must affect vector: $similarity", similarity < 0.98)
    }

    @Test fun fingerprintTracksExtractedContentButNotPresentation() {
        val record = CardRecord("1-a", File("1-a.wav"), "原始内容", 1)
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
