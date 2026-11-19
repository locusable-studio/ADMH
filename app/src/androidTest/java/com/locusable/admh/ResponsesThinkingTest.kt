package com.locusable.admh

import com.locusable.admh.ai.ResponsesClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ResponsesThinkingTest {
    @Test fun requestsAlwaysEnableReasoningWithoutChangingSource() {
        val original = JSONObject().put("input", "明天下午三点取快递")
            .put("reasoning", JSONObject().put("effort", "none"))
        val body = ResponsesClient.requestBody(original)
        assertEquals("low", body.getJSONObject("reasoning").getString("effort"))
        assertEquals(original.getString("input"), body.getString("input"))
        assertEquals("none", original.getJSONObject("reasoning").getString("effort"))
        assertEquals("low", ResponsesClient.requestBody(JSONObject())
            .getJSONObject("reasoning").getString("effort"))
    }
}
