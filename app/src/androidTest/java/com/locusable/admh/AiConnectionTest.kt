package com.locusable.admh

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.ui.settings.aiUrlWithSuffix
import com.locusable.admh.ui.settings.editableAiBaseUrl
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AiConnectionTest {
    @Test fun fixedSuffixPreservesRootAndVersionedEndpoints() {
        for (profile in AiProfile.entries) {
            for (base in listOf("https://example.com", "https://example.com/v1", "https://example.com/proxy/v1")) {
                val endpoint = "$base/${profile.endpointPath}"
                assertEquals(base, editableAiBaseUrl(endpoint, profile))
                assertEquals(endpoint, aiUrlWithSuffix(base, profile))
                assertEquals(endpoint, aiUrlWithSuffix("$endpoint/", profile))
                assertEquals(endpoint, AiConfig(aiUrlWithSuffix(base, profile)).endpoint(profile))
            }
        }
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
            assertEquals("test-secret-value", stored.apiKey)
            assertEquals("test-model", stored.model)
            assertFalse(File(directory, "ai-settings.enc").readText().contains("test-secret-value"))
        } finally { directory.deleteRecursively() }
    }
}
