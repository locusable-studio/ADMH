package com.locusable.cuip

import com.locusable.cuip.agent.*
import com.locusable.cuip.ai.*
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeAgentProtocolTest {
    @Test fun nativeCallAndEncryptedReasoningSurviveCheckpointReplay() {
        val items = JSONArray().put(JSONObject().put("type", "reasoning").put("id", "rs_1")
            .put("summary", JSONArray()).put("encrypted_content", "encrypted"))
            .put(JSONObject().put("type", "function_call").put("call_id", "call_1")
                .put("name", "search").put("arguments", """{"query":"车"}"""))
        val raw = AgentOutputFormat.readCommand(JSONObject().put("status", "completed").put("output", items).toString())
        val events = JSONArray().put(JSONObject().put("role", "assistant").put("callId", "call_1").put("content", raw))
            .put(AgentTranscript.toolResult("call_1", "search", JSONObject().put("candidates", JSONArray())))
        val input = AgentTranscript.modelInput(events)
        assertEquals("encrypted", input.getJSONObject(0).getString("encrypted_content"))
        assertEquals("function_call", input.getJSONObject(1).getString("type"))
        assertEquals("function_call_output", input.getJSONObject(2).getString("type"))
        assertEquals("call_1", input.getJSONObject(2).getString("call_id"))
        assertFalse(input.getJSONObject(1).getString("arguments").contains("_responseItems"))
    }

    @Test fun unfinishedCallCannotBeReplayedAsSuccess() {
        val events = JSONArray().put(JSONObject().put("role", "assistant").put("callId", "call_1")
            .put("content", """{"tool":"submit","entries":[]}"""))
        val input = AgentTranscript.modelInput(events)
        assertEquals("interrupted", JSONObject(input.getJSONObject(1).getString("output")).getString("status"))
    }

    @Test fun toolsAreNativeAndOnlyGeneralProfileRemains() {
        val request = IntakeModelRequest.request(AiConfig(), JSONArray(), 0, "UTC")
        assertEquals(listOf(AiProfile.GENERAL), AiProfile.entries.toList())
        assertEquals("required", request.getString("tool_choice"))
        assertFalse(request.getBoolean("parallel_tool_calls"))
        assertEquals(8, request.getJSONArray("tools").length())
        assertFalse(request.has("text"))
        val tool = request.getJSONArray("tools").getJSONObject(0)
        assertEquals("function", tool.getString("type"))
        assertTrue(tool.getJSONObject("parameters").getJSONObject("properties").has("entries"))
    }

    @Test fun knownCardCanBeReadWithoutSearchAndAnswerUsesItsRevision() = runBlocking {
        val commands = ArrayDeque(listOf("""{"tool":"read","id":"car"}""",
            """{"tool":"show_cards","ids":["car"],"answer":"车停在负三层。"}"""))
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { error("unnecessary search") },
            read = { CardMemory("car", 7, "车停在负三层", "note", 0) }).run("我的车呢？").single()
        assertEquals("车停在负三层。", result.getString("answer"))
        assertEquals(7, result.getJSONArray("queryCards").getJSONObject(0).getInt("revision"))
    }

    @Test fun modelCanPageCandidatesAndSearchMoreThanThreeTimes() = runBlocking {
        var calls = 0
        val result = IntakeAgent(next = { history ->
            val step = calls++
            if (step == 1) assertTrue(history.toString().contains("nextOffset"))
            if (step < 4) JSONObject().put("tool", "search").put("query", "笔记").put("offset", step * 10).toString()
            else """{"tool":"show_cards","ids":["card-34"],"answer":"找到这条笔记。"}"""
        }, search = { (0..39).map { CardMemory("card-$it", 0, "笔记$it", "note", 0) } }).run("找笔记")
        assertEquals(5, calls)
        assertEquals("card-34", result.single().getJSONArray("queryCards").getJSONObject(0).getString("id"))
    }
}
