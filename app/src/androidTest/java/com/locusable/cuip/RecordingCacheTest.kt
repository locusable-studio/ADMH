package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RecordingCacheTest {
    @Test fun cacheInvalidatesAfterWritesAndIsolatesDirectories() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(target.cacheDir, "record-cache-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) { override fun getFilesDir() = dir }
        try {
            assertNull(RecordingStore.cachedList(context))
            val empty = RecordingStore.list(context)
            assertSame(empty, RecordingStore.list(context))
            val id = RecordingStore.save(context, floatArrayOf(0.1f), "缓存测试")!!
            assertNull(RecordingStore.cachedList(context))
            val saved = RecordingStore.list(context)
            assertEquals(id, saved.single().id)
            assertSame(saved, RecordingStore.cachedList(context))
            assertNull(RecordingStore.cachedList(target))
            RecordingStore.archive(context, id)
            assertNull(RecordingStore.cachedList(context))
            assertTrue(RecordingStore.list(context).single().archived)
            RecordingStore.delete(context, id)
            assertTrue(RecordingStore.list(context).isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
