package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AiVerificationTest {
    @Test fun verificationPersistsAndEveryEditClearsIt() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "ai-settings-test-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = directory
            override fun getApplicationContext(): Context = this
        }
        try {
            for (profile in AiProfile.entries) {
                assertFalse(AiSettings.load(context, profile).verified)
                val original = AiConfig("https://example.com/v1", "test-key", "test-model", true)
                AiSettings.persist(context, original, profile).await()
                assertTrue(AiSettings.load(context, profile).verified)
                val first = AiSettings.persist(context, AiConfig("https://", "", ""), profile)
                val second = AiSettings.persist(context, AiConfig(original.baseUrl, original.apiKey, original.model), profile)
                first.await(); second.await()
                val changed = AiSettings.load(context, profile)
                assertFalse(changed.verified)
                assertEquals(original.model, changed.model)
                AiSettings.persist(context, AiConfig("", "", ""), profile).await()
                assertEquals("", AiSettings.load(context, profile).baseUrl)
                assertFalse(AiSettings.load(context, profile).verified)
            }
        } finally { directory.deleteRecursively() }
    }
}
