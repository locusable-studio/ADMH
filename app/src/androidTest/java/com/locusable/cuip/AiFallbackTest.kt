package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class AiFallbackTest {
    @Test fun onlyTwoVerifiedProfilesEnableAnalysisForNewRecords() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "ai-fallback-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        suspend fun save() = RecordingStore.save(context, floatArrayOf(0.1f), "测试记录")!!
        try {
            val first = save()
            assertEquals("note", RecordingStore.get(context, first)!!.category)
            val verified = AiConfig("https://example.com/v1", "test-key", "test-model", true)
            AiSettings.save(context, verified, AiProfile.GENERAL)
            assertEquals("note", RecordingStore.get(context, save())!!.category)
            AiSettings.save(context, verified, AiProfile.JEV)
            assertEquals("pending", RecordingStore.get(context, save())!!.category)
            AiSettings.save(context, AiConfig("https://example.com/v1", "test-key", "changed"), AiProfile.JEV)
            val last = RecordingStore.get(context, save())!!
            assertEquals("note", last.category)
            assertEquals("ready", last.aiState)
            assertEquals("note", RecordingStore.get(context, first)!!.category)
        } finally { directory.deleteRecursively() }
    }
}
