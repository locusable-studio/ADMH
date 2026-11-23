package com.locusable.admh

import com.locusable.admh.agent.AgentLoop
import com.locusable.admh.agent.RunState
import com.locusable.admh.agent.SessionJournal
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.application.conversation.ChatAgentProtocol
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentLoopTest {
    private class Journal : SessionJournal<JSONObject, ToolCall> {
        val events = JSONArray()
        val executions = mutableListOf<String>()
        var queued: ToolCall? = null
        override suspend fun context() = events
        override suspend fun pending() = queued
        override suspend fun accept(turn: JSONObject): ToolCall = ToolCall.fromJson(turn).also { queued = it }
        override suspend fun execute(call: ToolCall): RunState {
            executions.add(call.name)
            queued = null
            return if (call.name == "finish") RunState.COMPLETED else RunState.RUNNING
        }
        override suspend fun pause(reason: String) = Unit
    }

    @Test fun oneTaskCanWriteReadAndWriteAgain() = runBlocking {
        val journal = Journal()
        val tools = ArrayDeque(listOf("apply_changes", "read_note", "apply_changes", "finish"))
        val state = AgentLoop.create(journal, next = { ToolCall("call-${tools.size}", tools.removeFirst(), JSONObject()).toJson() }).run()
        assertEquals(RunState.COMPLETED, state)
        assertEquals(listOf("apply_changes", "read_note", "apply_changes", "finish"), journal.executions)
    }

    @Test fun journalFailureDoesNotExecuteUnrecordedResponse() = runBlocking {
        val journal = object : SessionJournal<JSONObject, ToolCall> {
            override suspend fun context() = JSONArray()
            override suspend fun pending(): ToolCall? = null
            override suspend fun accept(turn: JSONObject): ToolCall = error("disk full")
            override suspend fun execute(call: ToolCall): RunState { fail("must not execute before journal commit"); return RunState.RUNNING }
            override suspend fun pause(reason: String) = Unit
        }
        assertTrue(runCatching { AgentLoop.create(journal, next = { JSONObject() }).run() }.isFailure)
    }

    @Test fun advertisedTaskProgressToolCanBeDecodedAndDispatched() = runBlocking {
        val service = com.locusable.admh.tools.ToolsService<JSONObject>()
        service.registerAll(ChatAgentProtocol.tools()) { it.arguments }
        val advertised = service.schemas()
        assertTrue((0 until advertised.length()).any { advertised.getJSONObject(it).getString("name") == "update_task" })
        val args = JSONObject().put("goal", "整理笔记").put("progress", JSONArray().put("读取原文"))
            .put("remaining", JSONArray().put("整理摘要")).put("note_ids", JSONArray())
        val output = JSONArray().put(JSONObject().put("type", "function_call").put("call_id", "progress")
            .put("name", "update_task").put("arguments", args.toString()))
        val decoded = ChatAgentProtocol.decode(JSONObject().put("status", "completed").put("output", output).toString())
        val call = ToolCall.fromJson(decoded.getJSONArray("calls").getJSONObject(0))
        assertFalse(call.arguments.has("_argumentError"))
        assertEquals(args.toString(), service.execute(call).toString())
    }

    @Test fun providerCannotInvokeInternalChatToolsButPlainReplyCanFinish() {
        val output = JSONArray().put(JSONObject().put("type", "function_call").put("call_id", "internal")
            .put("name", "finish").put("arguments", "{}"))
        val rejected = ChatAgentProtocol.decode(JSONObject().put("status", "completed").put("output", output).toString())
        assertTrue(rejected.getJSONArray("calls").getJSONObject(0).getJSONObject("arguments").has("_argumentError"))

        val message = JSONArray().put(JSONObject().put("type", "message").put("role", "assistant")
            .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", "完成"))))
        val reply = ChatAgentProtocol.decode(JSONObject().put("status", "completed").put("output", message).toString())
        val finish = reply.getJSONArray("calls").getJSONObject(0)
        assertEquals("finish", finish.getString("name"))
        assertEquals("完成", finish.getJSONObject("arguments").getString("message"))
    }
}
