package com.locusable.admh.ai

import com.locusable.admh.agent.ContextTokens
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponsesClientTest {
    @Test fun requestDefaultsToLowEffortWithoutChangingTheCallersBody() {
        val original = JSONObject().put("model", "test").put("_usage_purpose", "test")
        val snapshot = original.toString()
        val body = ResponsesClient.requestBody(original)
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        assertFalse(body.has("_usage_purpose"))
        assertEquals(snapshot, original.toString())
    }

    @Test fun requestPreservesExplicitEffortAndReasoningOptions() {
        for (effort in listOf("none", "minimal", "medium", "high")) {
            val original = JSONObject().put("reasoning", JSONObject().put("effort", effort).put("summary", "auto"))
            val snapshot = original.toString()
            val body = ResponsesClient.requestBody(original)
            assertEquals(effort, body.getJSONObject("reasoning").getString("effort"))
            assertEquals("auto", body.getJSONObject("reasoning").getString("summary"))
            assertEquals(snapshot, original.toString())
        }
    }

    @Test fun summaryOnlyReasoningKeepsTheExistingLowEffortDefault() {
        val original = JSONObject().put("reasoning", JSONObject().put("summary", "auto"))
        val body = ResponsesClient.requestBody(original)
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        assertEquals("auto", body.getJSONObject("reasoning").getString("summary"))
        assertFalse(original.getJSONObject("reasoning").has("effort"))
    }

    @Test fun sharedLocalBudgetReservesExplicitOrDefaultOutputTokens() {
        val body = JSONObject().put("input", JSONArray().put(JSONObject().put("role", "user").put("content", "hello")))
        assertEquals(ContextTokens.CONTEXT_WINDOW - ContextTokens.DEFAULT_TASK_OUTPUT_TOKENS, ContextTokens.inputBudget(body))
        assertFalse(ContextTokens.exceedsBudget(body))
        body.put("max_output_tokens", ContextTokens.CHAT_OUTPUT_TOKENS)
        assertEquals(ContextTokens.CONTEXT_WINDOW - ContextTokens.CHAT_OUTPUT_TOKENS, ContextTokens.inputBudget(body))
        body.put("max_output_tokens", ContextTokens.CONTEXT_WINDOW)
        assertTrue(ContextTokens.exceedsBudget(body))
    }
}
