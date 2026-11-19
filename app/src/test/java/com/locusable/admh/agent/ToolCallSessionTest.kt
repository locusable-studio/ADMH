package com.locusable.admh.agent

import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeProtocol
import com.locusable.admh.capture.toolResponse
import kotlinx.coroutines.CancellationException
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
            AgentStep(JSONObject().put("status", "done"), if (command.name == "finish") "done" else null)
        }
        assertEquals("done", result)
        assertEquals(3, executions)
    }

    @Test fun interruptedParallelResponseReusesRecordedToolResults() = runBlocking {
        val items = JSONArray()
        for (name in listOf("first", "second")) {
            items.put(JSONObject().put("type", "function_call").put("name", name)
                .put("call_id", name).put("arguments", "{}"))
        }
        val body = JSONObject().put("status", "completed").put("output", items).toString()
        var durable = JSONArray()
        try {
            runToolSession<String>(JSONArray(), next = {
                com.locusable.admh.ai.ResponsesOutput.readCommand(body)
            }, checkpoint = { durable = JSONArray(it.toString()) }) { call ->
                if (call.name == "second") throw CancellationException()
                AgentStep(JSONObject().put("status", "ok"))
            }
            fail("Expected the second tool to be interrupted")
        } catch (_: CancellationException) { }

        val result = runToolSession(durable, next = { error("Pending tools must run before the model") }) { call ->
            assertEquals("second", call.id)
            AgentStep(JSONObject().put("status", "ok"), "done")
        }
        assertEquals("done", result)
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
        val submit = """{"tool":"submit","entries":[{"evidence":["材料周五截止"],"operation":"create","intent":{"mode":"auto","category":"auto","quote":""},"draft":{"category":"note","data":{"contentParts":["材料周五截止"]}}}]}"""
        val commands = ArrayDeque(listOf(submit, submit, """{"tool":"complete"}"""))
        var writes = 0
        var calls = 0
        val result = IntakeAgent(next = { history ->
            if (++calls == 3) assertTrue(JSONObject(history.getJSONObject(history.length() - 1).getString("content")).has("error"))
            commands.removeFirst()
        }, search = { emptyList() }, prepare = { text, _, _ -> JSONObject().put("text", text).put("category", "note") },
            execute = {
                writes++
                AgentToolResult(JSONObject().put("status", "saved"), committed = true)
            }).run("材料周五截止")
        assertEquals(1, writes)
        assertEquals(1, result.size)
    }

    @Test fun undeclaredOldToolsCannotExecuteBeforeCurrentSubmit() = runBlocking {
        val submit = """{"tool":"submit","entries":[{"evidence":["保存内容"],"operation":"create","intent":{"mode":"auto","category":"auto","quote":""},"draft":{"category":"note","data":{"contentParts":["保存内容"]}}}]}"""
        val commands = ArrayDeque(listOf("""{"tool":"stage","text":"保存内容"}""", """{"tool":"finish"}""", submit))
        var calls = 0
        val result = IntakeAgent(next = { history ->
            if (calls++ > 0) assertTrue(history.toString().contains("error"))
            commands.removeFirst()
        }, search = { emptyList() }).run("保存内容")
        assertEquals(3, calls)
        assertEquals(1, result.size)
        assertEquals("保存内容", result.single().getString("text"))
    }

}
