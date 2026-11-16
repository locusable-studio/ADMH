package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.data.CardRepository
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RecordingCacheTest {
    @Test fun cacheInvalidatesAfterWritesAndIsolatesDirectories() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(target.cacheDir, "record-cache-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) { override fun getFilesDir() = dir }
        try {
            assertNull(CardRepository.cachedList(context))
            val empty = CardRepository.list(context)
            assertSame(empty, CardRepository.list(context))
            val id = CardRepository.save(context, floatArrayOf(0.1f), "缓存测试")!!
            assertNull(CardRepository.cachedList(context))
            val saved = CardRepository.list(context)
            assertEquals(id, saved.single().id)
            assertSame(saved, CardRepository.cachedList(context))
            assertNull(CardRepository.cachedList(target))
            LegacyCardFixtures.archive(context, id)
            assertNull(CardRepository.cachedList(context))
            assertTrue(CardRepository.list(context).single().archived)
            CardRepository.delete(context, id)
            assertTrue(CardRepository.list(context).isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
