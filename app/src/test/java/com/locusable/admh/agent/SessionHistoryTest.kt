package com.locusable.admh.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionHistoryTest {
    @Test fun oversizedContextRemainsReadableWithoutOrphanedToolCalls() {
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", "事实内容".repeat(20000)))
        history.put(JSONObject().put("role", "assistant").put("callId", "read")
            .put("content", "{\"tool\":\"read\",\"id\":\"source\"}"))
        history.put(AgentTranscript.toolResult("read", "read", JSONObject().put("text", "实际结果")))
        val projected = SessionHistory.project(history, "committed=false")
        assertTrue(ContextTokens.input(projected) <= SessionHistory.TOKEN_BUDGET)
        val input = AgentTranscript.modelInput(projected)
        assertEquals(1, (0 until input.length()).count { input.getJSONObject(it).optString("type") == "function_call" })
        assertEquals(1, (0 until input.length()).count { input.getJSONObject(it).optString("type") == "function_call_output" })
        val page = SessionHistory.read(history, 0, 4000, 4000)
        assertEquals(8000, page.getInt("next_offset"))
        assertTrue(page.getBoolean("has_more"))
        assertEquals(history.getJSONObject(0).getString("content").substring(4000,8000), page.getString("content"))
    }

    @Test fun privateExecutionSnapshotsNeverReachHistoryReader() {
        val history = JSONArray().put(JSONObject().put("role", "tool").put("content", "visible")
            .put("prepared", JSONObject().put("secret", "internal")))
        assertFalse(SessionHistory.read(history, 0).toString().contains("internal"))
    }
}
