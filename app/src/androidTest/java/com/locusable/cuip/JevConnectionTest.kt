package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class JevConnectionTest {
    @Test fun jevProtocol() {
        for (base in listOf("https://example.com", "https://example.com/v1/", "https://example.com/v1/systemone")) {
            assertEquals("https://example.com/v1/systemone", AiConfig(base).endpoint(AiProfile.JEV))
        }
        val request = SystemOneClient.testRequest(AiConfig(model = "jev-test"))
        assertEquals("jev-test", request.getString("model"))
        assertEquals("connection test", request.getString("state"))
        assertEquals("noul", request.getJSONObject("questions").getJSONObject("ok").getString("type"))
        assertFalse(request.has("input"))
        SystemOneClient.validateResponse("""{"answers":{"ok":{"noul":0.99}}}""")
        for (value in listOf("true", "\"0.9\"", "null", "-0.1", "1.1")) {
            assertTrue(runCatching { SystemOneClient.validateResponse("""{"answers":{"ok":{"noul":$value}}}""") }.isFailure)
        }
        assertTrue(runCatching { SystemOneClient.validateResponse("""{"status":"completed","output":[]}""") }.isFailure)
    }
    @Test fun profilesRemainIndependent() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(target.cacheDir, "jev-test-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) { override fun getNoBackupFilesDir(): File = dir }
        try {
            assertEquals("https://api.typesafe.ai/v1", AiSettings.load(context, AiProfile.JEV).baseUrl)
            AiSettings.save(context, AiConfig(apiKey = "general-test", model = "general"))
            AiSettings.save(context, AiConfig("https://example.com/v1", "jev-test", "decision"), AiProfile.JEV)
            assertEquals("general-test", AiSettings.load(context).apiKey)
            assertEquals("jev-test", AiSettings.load(context, AiProfile.JEV).apiKey)
            assertEquals("decision", AiSettings.load(context, AiProfile.JEV).model)
            assertFalse(File(dir, AiProfile.JEV.fileName).readText().contains("jev-test"))
        } finally { dir.deleteRecursively() }
    }
}
