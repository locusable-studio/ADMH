package com.locusable.admh

import com.locusable.admh.agent.AgentLoop
import com.locusable.admh.agent.RunState
import com.locusable.admh.agent.SessionContext
import com.locusable.admh.agent.SessionJournal
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.canonicalJson
import com.locusable.admh.application.conversation.ChatAgentProtocol
import com.locusable.admh.domain.card.NoteText
import com.locusable.admh.tools.JsonSchema
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AgentLoopTest {
    @Test fun failedExecutionEndsWithFailureInsteadOfCompletion() = runBlocking {
        var requests = 0
        val journal = object : SessionJournal<JSONObject, ToolCall> {
            override suspend fun context() = JSONArray()
            override suspend fun pending(): ToolCall? = null
            override suspend fun accept(turn: JSONObject) = ToolCall("failed", "read", JSONObject())
            override suspend fun execute(call: ToolCall) = RunState.FAILED
            override suspend fun pause(reason: String) = Unit
        }
        val state = AgentLoop.create(journal, next = { requests++; JSONObject() }).run()
        assertEquals(RunState.FAILED, state)
        assertEquals(1, requests)
    }

    @Test fun topicToolsAreExposedWithValidatedArguments() {
        val schemas = ChatAgentProtocol.schemas()
        com.locusable.admh.tools.JsonSchema.validate("topics", schemas.getValue("search_topics"),
            JSONObject().put("query", "").put("after", 1000).put("before", 2000).put("limit", 10), "args")
        com.locusable.admh.tools.JsonSchema.validate("topics", schemas.getValue("read_topic"),
            JSONObject().put("id", "topic").put("offset", 10), "args")
        assertThrows(IllegalArgumentException::class.java) {
            com.locusable.admh.tools.JsonSchema.validate("topics", schemas.getValue("read_topic"), JSONObject(), "args")
        }
    }

    private class Journal : SessionJournal<JSONObject, ToolCall> {
        val events = JSONArray()
        val executions = mutableListOf<String>()
        var queued: ToolCall? = null
        var paused = false
        override suspend fun context() = events
        override suspend fun pending() = queued
        override suspend fun accept(turn: JSONObject): ToolCall = ToolCall.fromJson(turn).also { queued = it }
        override suspend fun execute(call: ToolCall): RunState {
            executions.add(call.name)
            queued = null
            return if (call.name == "finish") RunState.COMPLETED else RunState.RUNNING
        }
        override suspend fun pause(reason: String) { paused = true }
    }

    @Test fun oneTaskCanWriteReadAndWriteAgain() = runBlocking {
        val journal = Journal()
        val tools = ArrayDeque(listOf("apply_changes", "read_note", "apply_changes", "finish"))
        val state = AgentLoop.create(journal, next = { ToolCall("call-${tools.size}", tools.removeFirst(), JSONObject()).toJson() }).run()
        assertEquals(RunState.COMPLETED, state)
        assertEquals(listOf("apply_changes", "read_note", "apply_changes", "finish"), journal.executions)
    }

    @Test fun recoveryExecutesJournaledCallBeforeAnotherModelRequest() = runBlocking {
        val journal = Journal().apply { queued = ToolCall("durable-call", "apply_changes", JSONObject()) }
        var requests = 0
        AgentLoop.create(journal, next = {
            requests++
            assertEquals(listOf("apply_changes"), journal.executions)
            ToolCall("finish", "finish", JSONObject()).toJson()
        }).run()
        assertEquals(1, requests)
    }

    @Test fun budgetExhaustionPausesInsteadOfDiscardingTheTask() = runBlocking {
        val journal = Journal()
        var count = 0
        assertEquals(RunState.PAUSED, AgentLoop.create(journal, next = {
            ToolCall("call-${count++}", "read_note", JSONObject()).toJson()
        }, shouldContinue = { it < 3 }).run())
        assertTrue(journal.paused)
        assertEquals(3, journal.executions.size)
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

    @Test fun responsePreservesAllCallsAndReasoningForRecovery() {
        val output = JSONArray().put(JSONObject().put("type", "reasoning").put("encrypted_content", "opaque"))
        for (name in listOf("read_note", "apply_changes")) output.put(JSONObject().put("type", "function_call")
            .put("call_id", name).put("name", name).put("arguments", "{}"))
        val result = ChatAgentProtocol.decode(JSONObject().put("status", "completed").put("output", output).toString())
        assertEquals(2, result.getJSONArray("calls").length())
        assertEquals("opaque", result.getJSONArray("items").getJSONObject(0).getString("encrypted_content"))
    }

    @Test fun incompleteModelResponseCannotBecomeAToolCall() {
        assertTrue(runCatching { ChatAgentProtocol.decode("{\"status\":\"incomplete\",\"output\":[]}") }.isFailure)
    }

    @Test fun malformedArgumentsAreRepairableWithoutExecutingPartialJson() {
        val output = JSONArray().put(JSONObject().put("type", "function_call").put("call_id", "broken")
            .put("name", "apply_changes").put("arguments", "{\"changes\":"))
        val decoded = ChatAgentProtocol.decode(JSONObject().put("status", "completed").put("output", output).toString())
        assertTrue(decoded.getJSONArray("calls").getJSONObject(0).getJSONObject("arguments").has("_argumentError"))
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

    @Test fun intakeRequestUsesCurrentSkillCatalogOnce() {
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", "记下这件事"))
        com.locusable.admh.application.intake.IntakeSkills.registry().publish(history)
        val config = com.locusable.admh.ai.AiConfig("https://example.test/v1", "test", "scripted", true)
        val body = com.locusable.admh.application.intake.IntakeModelRequest.request(config, history, 1000, "Asia/Shanghai")
        assertTrue(body.getString("instructions").contains("【可用技能】"))
        assertEquals(1, body.getJSONArray("input").length())
        assertEquals("记下这件事", body.getJSONArray("input").getJSONObject(0).getString("content"))
        assertTrue(history.getJSONObject(1).has("skill_catalog"))
    }

    @Test fun generatedEditsDoNotNeedToBeVerbatimSpeech() {
        val patch = JSONObject().put("textEdits", JSONArray().put(JSONObject().put("before", "今天说了挺多项目的事")
            .put("after", "## 项目讨论\n- 明确范围\n- 安排后续工作")))
        assertEquals("## 项目讨论\n- 明确范围\n- 安排后续工作", NoteText.edit("今天说了挺多项目的事", patch))
    }

    @Test fun ambiguousEditCannotReplaceAnArbitraryOccurrence() {
        val patch = JSONObject().put("textEdits", JSONArray().put(JSONObject().put("before", "预算").put("after", "费用")))
        assertTrue(runCatching { NoteText.edit("预算待定，预算下周确认", patch) }.isFailure)
    }

    @Test fun compactionKeepsTaskAndRecentTurnWithoutResettingConversation() {
        val events = JSONArray()
        repeat(30) { index ->
            events.put(JSONObject().put("role", "user").put("content", "turn-$index " + "内容".repeat(400)))
            events.put(JSONObject().put("role", "assistant").put("content", "reply-$index " + "结果".repeat(400)))
        }
        val task = JSONObject().put("goal", "整理装修笔记").put("remaining", JSONArray(listOf("核对预算")))
        val context = SessionContext.build(events, task)
        assertTrue(context.toString().contains("整理装修笔记"))
        assertTrue(context.toString().contains("turn-29"))
        assertTrue(context.toString().contains("recall_conversation"))
        assertEquals(60, events.length())
    }

    @Test fun canonicalArgumentsIgnoreObjectFieldOrderButNotArrayOrder() {
        assertEquals(canonicalJson(JSONObject("{\"a\":1,\"b\":2}")), canonicalJson(JSONObject("{\"b\":2,\"a\":1}")))
        assertNotEquals(canonicalJson(JSONArray("[1,2]")), canonicalJson(JSONArray("[2,1]")))
    }

    @Test fun oversizedUserTurnKeepsItsRoleAndLatestCorrectionWithARecallPointer() {
        val text = "整理这些资料：" + "资料".repeat(SessionContext.TOKEN_BUDGET) + "最后纠正：保留所有原始笔记，只新建摘要。"
        val context = SessionContext.build(JSONArray().put(JSONObject().put("role", "user").put("content", text)
            .put("journal_position", 91)), JSONObject())
        val latest = context.getJSONObject(context.length() - 1)
        assertEquals("user", latest.getString("role"))
        assertTrue(latest.getString("content").endsWith("最后纠正：保留所有原始笔记，只新建摘要。"))
        assertTrue(latest.getString("content").contains("event_position=91"))
        assertTrue(com.locusable.admh.agent.ContextTokens.input(context) <= SessionContext.TOKEN_BUDGET)
    }

    @Test fun compactionNeverKeepsOnlyHalfOfAMultiCallResponse() {
        val events = JSONArray().put(JSONObject().put("role", "user").put("content", "整理笔记"))
        val items = JSONArray()
        for (id in listOf("one", "two")) items.put(JSONObject().put("type", "function_call").put("call_id", id)
            .put("name", "read_note").put("arguments", "{}"))
        events.put(JSONObject().put("role", "assistant").put("content", "").put("responseItems", items))
        for (id in listOf("one", "two")) events.put(com.locusable.admh.agent.AgentTranscript.toolResult(id, "read_note",
            JSONObject().put("content", "资料".repeat(SessionContext.TOKEN_BUDGET))))
        events.put(JSONObject().put("role", "user").put("content", "继续"))
        val context = SessionContext.build(events, JSONObject())
        val input = com.locusable.admh.agent.AgentTranscript.modelInput(context)
        assertFalse(input.toString().contains("function_call_output"))
        assertTrue(input.toString().contains("继续"))
        assertTrue(com.locusable.admh.agent.ContextTokens.input(context) <= SessionContext.TOKEN_BUDGET)
    }
}
