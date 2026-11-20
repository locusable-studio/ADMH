package com.locusable.admh.agent

import com.locusable.admh.tools.canonicalJson

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.MemoryExtractionTool
import com.locusable.admh.capture.toolResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskAgentTest {
    private val config = AiConfig("https://example.test/v1", "test", "scripted", true)
    private val source = JSONObject().put("id", "a").put("text", "周五下午三点截止提交材料").put("started_at", 1000)
    private fun skill() = MemoryExtractionTool(mapOf("a" to source), emptyMap()) { _, draft, _ ->
        JSONObject().put("category", draft.getString("category")).put("reminderAt", 123456L)
    }
    private fun card(id: String = "a", text: String = "周五下午三点截止提交材料") = JSONObject()
        .put("title", "材料截止时间").put("content", text).put("sources", JSONArray(listOf(id)))
    private fun cards(vararg values: JSONObject) = JSONObject().put("cards", JSONArray(values.toList()))
    private fun input() = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray().put(source).toString()))

    @Test fun backgroundMemoryIsSeparateFromEvidenceAndCannotSupplyNewSources() = runBlocking {
        for (fixedInput in listOf(false, true)) {
            val memory = "先写结论。旧材料编号是 b。"
            val original = input()
            var requests = 0
            var writes = 0
            runTaskAgent(config, original, skill(), fixedInput = fixedInput, execution = TaskExecution(
                longTermMemory = memory,
                commit = { result, _ ->
                    writes++
                    assertEquals("a", result.single().getJSONArray("memorySources").getString(0))
                },
            )) { _, _, body ->
                val items = body.getJSONArray("input")
                assertEquals(memory, JSONObject(items.getJSONObject(0).getString("content")).getString("longTermMemory"))
                assertEquals(original.getJSONObject(0).getString("content"), items.getJSONObject(1).getString("content"))
                assertTrue(body.getString("instructions").contains("事实、时间、主题边界和来源必须来自当前批次"))
                if (++requests == 1) toolResponse("extract_memories", cards(card(id = "b")))
                else {
                    assertEquals(0, writes)
                    toolResponse("extract_memories", cards(card()))
                }
            }
            assertEquals(2, requests)
            assertEquals(1, writes)
        }
    }

    @Test fun tinyContextPagesAreRejectedAndNormalPagesRemainBounded() = runBlocking {
        val commands = ArrayDeque(listOf(
            toolResponse("read_context",JSONObject().put("section","sources").put("limit",100)),
            toolResponse("read_context",JSONObject().put("section","sources").put("limit",4000)),
            toolResponse("extract_memories",cards(card())),
            toolResponse("finish",JSONObject())))
        var calls = 0
        runTaskAgent(config,input(),skill(),mapOf("sources" to "原始资料".repeat(2000))) { _,_,body ->
            calls++
            if (calls in 2..3) {
                val input = body.getJSONArray("input")
                val output = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                if (calls == 2) assertTrue(output.has("error")) else {
                    assertEquals(4000,output.getInt("next_offset"))
                    assertTrue(output.getBoolean("has_more"))
                }
            }
            commands.removeFirst()
        }
        assertEquals(4,calls)
    }
    @Test fun unknownEvidenceCanBeRepairedBeforeFinish()
 = runBlocking {
        val commands = ArrayDeque(listOf(
            toolResponse("extract_memories", cards(card("invented"))),
            toolResponse("read_context", JSONObject().put("section", "sources")),
            toolResponse("extract_memories", cards(card())),
            toolResponse("finish", JSONObject()),
        ))
        var calls = 0
        val result = runTaskAgent(config, input(), skill(), mapOf("sources" to JSONArray().put(source))) { _, _, body ->
            calls++
            if (calls == 2) {
                val history = body.getJSONArray("input")
                assertTrue(JSONObject(history.getJSONObject(history.length() - 1).getString("output")).has("error"))
            }
            commands.removeFirst()
        }
        assertEquals(4, calls)
        assertEquals("a", result.single().getJSONArray("memorySources").getString(0))
    }

    @Test fun failedReplacementInvalidatesEarlierProposalAndFinishMustWait() = runBlocking {
        val commands = ArrayDeque(listOf(
            toolResponse("finish", JSONObject()),
            toolResponse("extract_memories", cards(card())),
            toolResponse("extract_memories", cards(card("unknown"))),
            toolResponse("finish", JSONObject()),
            toolResponse("extract_memories", cards()),
            toolResponse("finish", JSONObject()),
        ))
        var calls = 0
        val result = runTaskAgent(config, input(), skill()) { _, _, body ->
            calls++
            if (calls == 5) {
                val history = body.getJSONArray("input")
                assertTrue(JSONObject(history.getJSONObject(history.length() - 1).getString("output")).has("error"))
            }
            commands.removeFirst()
        }
        assertTrue(result.isEmpty())
        assertEquals(6, calls)
    }

    @Test fun candidateReminderNeverBecomesScheduled() = runBlocking {
        val todo = card().put("structured", JSONObject().put("category", "todo").put("data", JSONObject()
            .put("content", "提交材料").put("due_at", JSONObject.NULL).put("needs_confirmation", true).put("time_complete", false)))
        val commands = ArrayDeque(listOf(toolResponse("extract_memories", cards(todo)), toolResponse("finish", JSONObject())))
        val result = runTaskAgent(config, input(), skill()) { _, _, _ -> commands.removeFirst() }.single()
        assertEquals(0, result.getLong("reminderAt"))
        assertEquals(123456, result.getLong("suggestedReminderAt"))
        assertEquals("none", result.getString("reminderState"))
    }

    @Test fun validProposalWithoutFinishIsNotReturnedOnCancellation() = runBlocking {
        var calls = 0
        try {
            runTaskAgent(config, input(), skill()) { _, _, _ ->
                if (++calls == 1) toolResponse("extract_memories", cards(card())) else throw CancellationException()
            }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals(2, calls)
    }

    @Test fun malformedReplacementCannotFinishAnOlderProposal() = runBlocking {
        val malformed = JSONObject(toolResponse("extract_memories", JSONObject())).apply {
            getJSONArray("output").getJSONObject(0).put("arguments", "{")
        }.toString()
        val commands = ArrayDeque(listOf(toolResponse("extract_memories", cards(card())), malformed,
            toolResponse("finish", JSONObject()), toolResponse("extract_memories", cards()), toolResponse("finish", JSONObject())))
        var calls = 0
        val result = runTaskAgent(config, input(), skill()) { _, _, body ->
            if (++calls == 4) {
                val history = body.getJSONArray("input")
                assertTrue(JSONObject(history.getJSONObject(history.length() - 1).getString("output")).has("error"))
            }
            commands.removeFirst()
        }
        assertTrue(result.isEmpty())
        assertEquals(5, calls)
    }

    @Test fun explicitSubmissionCommitsAndConcludesInOneModelRequest() = runBlocking {
        var requests = 0
        var writes = 0
        val result = runTaskAgent(config, input(), skill(), execution = TaskExecution(commit = { value, receipt ->
            writes++
            assertEquals("a", value.single().getJSONArray("memorySources").getString(0))
            assertEquals("extract_memories", receipt.getString("tool"))
            assertTrue(receipt.getString("call_id").isNotBlank())
        })) { _, _, body ->
            requests++
            val tools = body.getJSONArray("tools").toString()
            assertTrue(body.getString("instructions").contains(com.locusable.admh.application.time.DateTimeSkill.definition.content))
            assertFalse(tools.contains("\"name\":\"skill\""))
            assertFalse(tools.contains("\"name\":\"finish\""))
            assertFalse(tools.contains("save_result"))
            toolResponse("extract_memories", cards(card()))
        }
        assertEquals(1, requests)
        assertEquals(1, writes)
        assertEquals(1, result.size)
    }

    @Test fun intakeMemoryExtractionSkillUsesTheRegisteredContract() {
        val definition = com.locusable.admh.application.intake.IntakeMemoryExtractionSkill.definition
        val intake = com.locusable.admh.application.intake.IntakeSkills.registry()
        val chat = com.locusable.admh.application.conversation.ChatAgentProtocol.skills(1000, "Asia/Shanghai")
        val content = intake.load(definition.name).getString("content")
        assertThrows(IllegalArgumentException::class.java) { chat.load(definition.name) }
        assertThrows(IllegalArgumentException::class.java) { intake.load("memory-assistant") }
        assertEquals(definition.content, content)
        assertFalse(definition.description.contains("卡片"))
        assertFalse(content.contains("卡片"))
        val sections = listOf("【任务】", "【输入】", "【规则】", "【输出】").map(content::indexOf)
        assertTrue(sections.first() >= 0 && sections.zipWithNext().all { (first, second) -> first < second })
    }

    @Test fun dateTimeSkillCanBeLoadedByInteractiveAndBackgroundAgents() = runBlocking {
        val definition = com.locusable.admh.application.time.DateTimeSkill.definition
        assertEquals(definition.content, com.locusable.admh.application.intake.IntakeSkills.registry()
            .load(definition.name).getString("content"))
        assertEquals(definition.content, com.locusable.admh.application.conversation.ChatAgentProtocol
            .skills(1000, "Asia/Shanghai").load(definition.name).getString("content"))
        val commands = ArrayDeque(listOf(toolResponse("skill", JSONObject().put("name", definition.name)),
            toolResponse("extract_memories", cards()), toolResponse("finish", JSONObject())))
        var requests = 0
        runTaskAgent(config, input(), skill()) { _, _, body ->
            if (++requests == 2) {
                val input = body.getJSONArray("input")
                val output = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                assertEquals(definition.content, output.getString("content"))
            }
            commands.removeFirst()
        }
        assertEquals(3, requests)
    }

    @Test fun invalidSubmissionOnlyWritesAfterModelCorrectsEvidence() = runBlocking {
        var requests = 0
        var writes = 0
        runTaskAgent(config, input(), skill(), execution = TaskExecution(commit = { _, _ -> writes++ })) { _, _, body ->
            if (++requests == 1) toolResponse("extract_memories", cards(card("invented")))
            else {
                assertEquals(0, writes)
                val messages = body.getJSONArray("input")
                val output = JSONObject(messages.getJSONObject(messages.length() - 1).getString("output"))
                assertTrue(output.has("error"))
                toolResponse("extract_memories", cards(card()))
            }
        }
        assertEquals(2, requests)
        assertEquals(1, writes)
    }

    @Test fun journaledCommitResumesWithoutAnotherModelRequestOrDuplicateWrite() = runBlocking {
        var interrupted: JSONArray? = null
        try {
            runTaskAgent(config, input(), skill(), execution = TaskExecution(
                checkpoint = { interrupted = JSONArray(it.toString()) },
                commit = { _, _ -> throw CancellationException() },
            )) { _, _, _ -> toolResponse("extract_memories", cards(card())) }
            fail("Expected interrupted commit")
        } catch (_: CancellationException) { }

        var completed: JSONArray? = null
        var writes = 0
        val result = runTaskAgent(config, input(), skill(), execution = TaskExecution(
            history = interrupted, checkpoint = { completed = JSONArray(it.toString()) },
            commit = { _, _ -> writes++ },
        )) { _, _, _ -> error("A pending call already carries the decision") }
        val recovered = runTaskAgent(config, input(), skill(), execution = TaskExecution(
            history = completed, commit = { _, _ -> error("Already committed") },
        )) { _, _, _ -> error("A committed call already concluded the task") }
        assertEquals(1, writes)
        assertEquals(result.single().toString(), recovered.single().toString())
    }

    @Test fun recoveryDoesNotRevalidateSupersededProposals() = runBlocking {
        val history = input()
            .put(AgentTranscript.toolResult("old", "extract_memories", JSONObject()
                .put("status", "validated").put("proposal", cards(card("source-no-longer-available")))))
            .put(AgentTranscript.toolResult("latest", "extract_memories", JSONObject()
                .put("status", "validated").put("proposal", cards(card()))))
        val result = runTaskAgent(config, input(), skill(), execution = TaskExecution(history = history)) { _, _, _ ->
            toolResponse("finish", JSONObject())
        }
        assertEquals("a", result.single().getJSONArray("memorySources").getString(0))
    }

    @Test fun recoveryPreservesOriginalRevisionSnapshotAcrossUserEdits() = runBlocking {
        val original = JSONObject().put("category", "note").put("text", "原记录").put("revision", 1)
        val edited = JSONObject(original.toString()).put("text", "用户新修改").put("revision", 2)
        fun updatingSkill(previous: JSONObject) = MemoryExtractionTool(mapOf("a" to source), mapOf("existing" to previous)) { _, _, _ -> error("note only") }
        val proposal = cards(card().put("target_id", "existing"))
        var snapshot: JSONArray? = null
        var calls = 0
        try {
            runTaskAgent(config, input(), updatingSkill(original), execution = TaskExecution(checkpoint = { snapshot = JSONArray(it.toString()) })) { _, _, body ->
                if (++calls == 1) toolResponse("extract_memories", proposal) else {
                    assertFalse(body.toString().contains("_expected"))
                    throw CancellationException()
                }
            }
            fail("Must interrupt before save")
        } catch (_: CancellationException) { }
        val result = runTaskAgent(config, input(), updatingSkill(edited), execution = TaskExecution(history = snapshot)) { _, _, _ ->
            toolResponse("finish", JSONObject())
        }.single()
        assertEquals(canonicalJson(original), result.getString("_expected"))
        assertThrows(IllegalArgumentException::class.java) {
            com.locusable.admh.domain.memory.MemoryCardUpdate.merge(edited, result)
        }
        Unit
    }
}
