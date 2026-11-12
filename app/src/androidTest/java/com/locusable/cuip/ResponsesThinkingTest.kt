package com.locusable.cuip

import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.AiProfile
import com.locusable.cuip.ai.ResponsesClient
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ResponsesThinkingTest {
    @Test fun generalRequestsDisableThinkingWithoutChangingSource() {
        val original = JSONObject().put("input", "明天下午三点取快递")
            .put("reasoning", JSONObject().put("effort", "high"))
        val body = ResponsesClient.requestBody(AiProfile.GENERAL, original)
        assertEquals("none", body.getJSONObject("reasoning").getString("effort"))
        assertEquals(original.getString("input"), body.getString("input"))
        assertEquals("high", original.getJSONObject("reasoning").getString("effort"))
        assertEquals("none", ResponsesClient.requestBody(AiProfile.GENERAL, JSONObject())
            .getJSONObject("reasoning").getString("effort"))
    }

@Test fun thinkingOnlyEnabledForOfficialGeneralProviders() {
    for (url in listOf("https://api.deepseek.com/responses", "https://api.openai.com/v1/responses")) {
        val config = AiConfig(baseUrl = url, thinkingEnabled = true)
        assertTrue(config.supportsThinking)
        assertEquals("low", ResponsesClient.requestBody(AiProfile.GENERAL, JSONObject(), config)
            .getJSONObject("reasoning").getString("effort"))
        assertFalse(ResponsesClient.requestBody(AiProfile.JEV, JSONObject(), config).has("reasoning"))
    }
    for (url in listOf("https://example.com/v1", "https://api.openai.com.example.com", "https://api.deepseek.com@evil.com", "invalid")) {
        val config = AiConfig(baseUrl = url, thinkingEnabled = true)
        assertFalse(config.supportsThinking)
        assertEquals("none", ResponsesClient.requestBody(AiProfile.GENERAL, JSONObject(), config)
            .getJSONObject("reasoning").getString("effort"))
    }
}

    @Test fun systemOneDoesNotReceiveUnsupportedThinkingParameters() {
        val original = JSONObject().put("model", "decision-model").put("state", "取快递")
            .put("questions", JSONObject())
        val body = ResponsesClient.requestBody(AiProfile.JEV, original)
        assertEquals(original.toString(), body.toString())
        assertFalse(body.has("reasoning"))
        assertFalse(body.has("thinking"))
    }
}
