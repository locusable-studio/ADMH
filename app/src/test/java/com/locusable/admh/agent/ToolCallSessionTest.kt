package com.locusable.admh.agent

import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeProtocol
import com.locusable.admh.capture.toolResponse
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolCallSessionTest {
    @Test fun parallelCallsExecuteSeriallyAndReturnAllResultsToModel() = runBlocking {
        val first = JSONObject(toolResponse("first", JSONObject())).getJSONArray("output").getJSONObject(0)
        val second = JSONObject(toolResponse("second", JSONObject())).getJSONArray("output").getJSONObject(0)
        val parallel = JSONObject().put("status", "completed").put("output", JSONArray().put(first).put(second)).toString()
        var calls = 0
        var executions = 0
        val history = JSONArray()
        val result = runToolSession(history, next = {
            calls++
            if (calls == 1) com.locusable.admh.ai.ResponsesOutput.readCommand(parallel) else {
                val results = AgentTranscript.modelInput(it)
                assertEquals(2, (0 until results.length()).count { i -> results.getJSONObject(i).optString("type") == "function_call_output" })
                com.locusable.admh.ai.ResponsesOutput.readCommand(toolResponse("finish", JSONObject()))
            }
        }) { command ->
            executions++
            AgentStep(JSONObject().put("status", "done"), if (command.getString("tool") == "finish") "done" else null)
        }
        assertEquals("done", result)
        assertEquals(3, executions)
    }

    @Test fun intakeStillSearchesAndReturnsObservedResultsThroughSharedLoop() = runBlocking {
        val commands = ArrayDeque(listOf("""{"tool":"search","query":"通知"}""",
            """{"tool":"show_cards","ids":[],"answer":"未找到"}""", """{"tool":"complete"}"""))
        var executions = 0
        var completions = 0
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, execute = {
            executions++
            AgentToolResult(JSONObject().put("status", "shown"))
        }, complete = { completions++ }).run("查找通知")
        assertEquals(1, executions)
        assertEquals(1, completions)
        assertEquals("未找到", result.single().getString("answer"))
    }

    @Test fun intakeCannotWriteAgainAfterCommittedResult() = runBlocking {
        val stage = """{"tool":"stage","text":"材料周五截止"}"""
        val commands = ArrayDeque(listOf(stage, """{"tool":"finish"}""", stage, """{"tool":"complete"}"""))
        var writes = 0
        var calls = 0
        val result = IntakeAgent(next = { history ->
            if (++calls == 4) assertTrue(JSONObject(history.getJSONObject(history.length() - 1).getString("content")).has("error"))
            commands.removeFirst()
        }, search = { emptyList() }, extract = { text, _ -> JSONObject().put("text", text).put("category", "note") },
            execute = {
                writes++
                AgentToolResult(JSONObject().put("status", "saved"), committed = true)
            }).run("材料周五截止")
        assertEquals(1, writes)
        assertEquals(1, result.size)
    }
}
