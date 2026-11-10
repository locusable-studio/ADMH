package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.data.CardRepository
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AiFallbackTest {
    @Test fun onlyTwoVerifiedProfilesEnableAnalysisForNewRecords() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "ai-fallback-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getApplicationContext(): Context = this
        }
        suspend fun save() = CardRepository.save(context, floatArrayOf(0.1f), "测试记录", aiReady = AiSettings.ready(context))!!
        try {
            val first = save()
            assertEquals("awaiting_model", CardRepository.get(context, first)!!.aiState)
            val verified = AiConfig("https://example.com/v1", "test-key", "test-model", true)
            AiSettings.save(context, verified, AiProfile.GENERAL)
            assertEquals("pending", CardRepository.get(context, save())!!.category)
            AiSettings.save(context, verified, AiProfile.JEV)
            assertEquals("pending", CardRepository.get(context, save())!!.category)
            AiSettings.save(context, AiConfig("https://example.com/v1", "test-key", "changed"), AiProfile.JEV)
            val last = CardRepository.get(context, save())!!
            assertEquals("pending", last.category)
            assertEquals("awaiting_model", last.aiState)
            assertEquals("pending", CardRepository.get(context, first)!!.category)
        } finally { directory.deleteRecursively() }
    }
}
