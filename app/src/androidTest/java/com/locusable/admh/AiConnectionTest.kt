package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AiConnectionTest {
    @Test fun officialProvidersUseFixedEndpoints() {
        assertEquals("https://api.openai.com/v1/responses", AiConfig(AiProvider.OPENAI.baseUrl).endpoint())
        assertEquals("https://api.deepseek.com/responses", AiConfig(AiProvider.DEEPSEEK.baseUrl).endpoint())
    }

    @Test fun endpointsAndValidation() {
        assertEquals("https://example.com/v1/responses", AiConfig("https://example.com").endpoint())
        assertEquals("https://example.com/proxy/v1/responses", AiConfig("https://example.com/proxy/v1/").endpoint())
        assertEquals("https://example.com/v1/responses", AiConfig("https://example.com/v1/responses/").endpoint())
        listOf("http://example.com", "https://user:pass@example.com", "https://example.com?key=secret").forEach {
            assertTrue(runCatching { AiConfig(it).endpoint() }.isFailure)
        }
    }
    @Test fun responsesContract() {
        val request = ResponsesClient.testRequest(AiConfig(apiKey = "test-secret", model = "test-model"))
        assertFalse(request.getBoolean("store"))
        assertEquals("test-model", request.getString("model"))
        assertFalse(request.toString().contains("test-secret"))
        ResponsesClient.validateResponse("""{"status":"completed","output":[{"type":"function_call","call_id":"test-1","name":"connection_test","arguments":"{\"ok\":true}"}]}""")
        listOf("""{"choices":[]}""", """{"status":"incomplete","output":[]}""",
            """{"status":"completed","output":[{"type":"message","content":[{"type":"refusal","refusal":"no"}]}]}""").forEach {
            assertTrue(runCatching { ResponsesClient.validateResponse(it) }.isFailure)
        }
    }
    @Test fun encryptedSettingsRoundTrip() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(target.cacheDir, "ai-test-${System.nanoTime()}").apply { mkdirs() }
        val isolated = object : ContextWrapper(target) { override fun getNoBackupFilesDir(): File = directory }
        try {
            assertEquals("", AiSettings.load(isolated).apiKey)
            AiSettings.save(isolated, AiConfig("https://example.com/v1", "test-secret-value", "test-model"))
            val stored = AiSettings.load(isolated)
            val openAi = AiConfig(AiProvider.OPENAI.baseUrl, "test-openai", "openai-model", verified = true)
            AiSettings.save(isolated, openAi)
            assertEquals("", AiSettings.loadProvider(isolated, AiProfile.GENERAL, AiProvider.DEEPSEEK).apiKey)
            AiSettings.save(isolated, AiConfig(AiProvider.DEEPSEEK.baseUrl, "test-deepseek", "deepseek-model"))
            val restored = AiSettings.loadProvider(isolated, AiProfile.GENERAL, AiProvider.OPENAI)
            assertEquals(openAi.apiKey, restored.apiKey)
            assertEquals(openAi.model, restored.model)
            assertTrue(restored.verified)
            assertEquals("test-secret-value", stored.apiKey)
            assertEquals("test-model", stored.model)
            assertFalse(File(directory, "ai-settings.enc").readText().contains("test-secret-value"))
        } finally { directory.deleteRecursively() }
    }
}
