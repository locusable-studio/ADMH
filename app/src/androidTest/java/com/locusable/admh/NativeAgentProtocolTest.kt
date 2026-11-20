package com.locusable.admh

import com.locusable.admh.agent.*
import com.locusable.admh.ai.*
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeModelRequest
import com.locusable.admh.application.intake.IntakeProtocol
import com.locusable.admh.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NativeAgentProtocolTest {
    @Test fun nativeCallAndEncryptedReasoningSurviveCheckpointReplay() {
        val items = JSONArray().put(JSONObject().put("type", "reasoning").put("id", "rs_1")
            .put("summary", JSONArray()).put("encrypted_content", "encrypted").put("status", "completed"))
            .put(JSONObject().put("type", "function_call").put("call_id", "call_1")
                .put("name", "search").put("arguments", """{"query":"车"}"""))
        val route = ResponsesCompatibility(AiConfig(model = "openai-model"))
        val raw = com.locusable.admh.ai.ResponsesOutput.readCommand(JSONObject().put("status", "completed").put("output", items).toString())
        val events = JSONArray().put(JSONObject().put("role", "assistant").put("callId", "call_1").put("content", raw)
            .put("responseRoute", route.route))
            .put(AgentTranscript.toolResult("call_1", "search", JSONObject().put("candidates", JSONArray())))
        val input = route.input(events)
        assertEquals("encrypted", input.getJSONObject(0).getString("encrypted_content"))
        assertEquals("function_call", input.getJSONObject(1).getString("type"))
        assertEquals("function_call_output", input.getJSONObject(2).getString("type"))
        assertEquals("call_1", input.getJSONObject(2).getString("call_id"))
        assertFalse(input.getJSONObject(0).has("status"))
        assertFalse(input.getJSONObject(1).getString("arguments").contains("_responseItems"))
        val deepSeek = ResponsesCompatibility(AiConfig(AiProvider.DEEPSEEK.baseUrl, model = "deepseek-model"))
        val switched = deepSeek.input(events)
        assertEquals(2, switched.length())
        assertEquals("function_call", switched.getJSONObject(0).getString("type"))
        assertEquals("call_1", switched.getJSONObject(1).getString("call_id"))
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
        assertEquals("auto", request.getString("tool_choice"))
        assertFalse(request.getBoolean("parallel_tool_calls"))
        assertFalse(request.has("text"))
        val tools = request.getJSONArray("tools")
        val tool = (0 until tools.length()).map(tools::getJSONObject).single { it.getString("name") == "submit" }
        assertEquals("function", tool.getString("type"))
        assertTrue(tool.getJSONObject("parameters").getJSONObject("properties").has("entries"))
    }

    @Test fun thinkingRequestsDoNotForceToolSelection() {
        for (url in listOf("https://api.deepseek.com/responses", "https://api.openai.com/v1/responses")) {
            val config = AiConfig(baseUrl = url)
            assertEquals("auto", IntakeModelRequest.request(config, JSONArray(), 0, "UTC").getString("tool_choice"))
            assertEquals("required", ResponsesClient.testRequest(config).getString("tool_choice"))
        }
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
private fun textResponse(text: String) = com.locusable.admh.ai.ResponsesOutput.readCommand(JSONObject().put("status", "completed")
    .put("output", JSONArray().put(JSONObject().put("type", "message").put("role", "assistant")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text))))).toString())

@Test fun naturalFinalResponseSettlesOnlyAnObservedToolResult() = runBlocking {
    val commands = ArrayDeque(listOf("""{"tool":"search","query":"车"}""",
        """{"tool":"show_cards","ids":["car"],"answer":"负三层"}""", textResponse("车在负三层。")))
    var settled = 0
    var checkpoint = JSONArray()
    IntakeAgent(next = { commands.removeFirst() },
        search = { listOf(CardMemory("car", 1, "负三层", "note", 0)) },
        execute = { AgentToolResult(JSONObject().put("status", "observed")) },
        complete = { settled++ }, checkpoint = { checkpoint = JSONArray(it.toString()) }).run("车在哪")
    assertEquals(1, settled)
    val input = AgentTranscript.modelInput(checkpoint)
    assertEquals("message", input.getJSONObject(input.length() - 1).getString("type"))
    assertFalse(input.toString().contains("_response"))
}

@Test fun textWithoutExecutionReturnsToModelAndDoesNotBecomeACard() = runBlocking {
    var calls = 0
    val result = IntakeAgent(next = { history ->
        if (calls++ == 0) textResponse("已经修改") else {
            assertEquals("system", history.getJSONObject(history.length() - 1).getString("role"))
            val actualUserTurns = (0 until history.length()).map(history::getJSONObject)
                .filter { it.optString("role") == "user" && !it.has("skill_catalog") }
            assertEquals(listOf("改一下"), actualUserTurns.map { it.getString("content") })
            """{"tool":"clarify","issue":"reference","question":"要修改哪一张卡片？"}"""
        }
    }, search = { emptyList() }).run("改一下")
    assertEquals("needs_confirmation", result.single().getString("aiState"))
    assertEquals(2, calls)
}

@Test fun parallelCallsReceiveMatchingFailuresWithoutPartialExecution() = runBlocking {
    val items = JSONArray().put(JSONObject().put("type", "function_call").put("call_id", "a").put("name", "search").put("arguments", "{}"))
        .put(JSONObject().put("type", "function_call").put("call_id", "b").put("name", "read").put("arguments", "{}"))
    var calls = 0
    IntakeAgent(next = { history ->
        if (calls++ == 0) com.locusable.admh.ai.ResponsesOutput.readCommand(JSONObject().put("status", "completed").put("output", items).toString()) else {
            val projected = AgentTranscript.modelInput(history)
            val outputs = (0 until projected.length()).map { projected.getJSONObject(it) }.filter { it.optString("type") == "function_call_output" }
            assertEquals(listOf("a", "b"), outputs.map { it.getString("call_id") })
            assertTrue(outputs.all { JSONObject(it.getString("output")).has("error") })
            """{"tool":"acknowledge"}"""
        }
    }, search = { error("must not execute rejected batch") }, read = { error("must not execute rejected batch") }).run("好的")
    assertEquals(2, calls)
}

}
