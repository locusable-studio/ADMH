package com.locusable.admh

import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryVectors

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.capture.*
import com.locusable.admh.symbols.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class LiveMemoryVectorTest {
    @Test fun actualEmbeddingModelIndexesAndRetrievesExistingMemory() = runBlocking {
        withTimeout(120_000) {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            assertEquals(EmbeddingModelState.Ready, EmbeddingModelStore.get(context).state.value)
            while (true) {
                val pending = MemoryVectors.pending(context)
                if (pending.isEmpty()) break
                for (row in pending) MemoryVectors.save(context, row,
                    checkNotNull(SymbolMatcher.embedContent(context, row.text)))
            }
            val row = MemoryStore.list(context).firstOrNull() ?: return@withTimeout
            val matches = MemoryVectors.search(context, row.text.take(300), limit = 20)
            assertTrue(matches.any { it.id == row.id })
            assertTrue(MemoryVectors.pending(context).isEmpty())
        }
    }
}
