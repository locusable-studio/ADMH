package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskReceipts
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.*
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolCall
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalAgentPolicyTest {
    @Test fun generatedTextOmitsMissingDetailsAcrossJournalTasks() {
        val tasks = mapOf(
            "organize_journal" to AppPrompts.Journal.organize,
            "summarize_journal" to AppPrompts.Journal.summary,
            "answer_journal" to AppPrompts.Journal.answer,
        )
        for ((id, prompt) in tasks) {
            val instructions = listOf(AppPrompts.Common.language("zh"), JournalSkills.instructions(id), prompt).joinToString("\n")
            assertTrue(id, instructions.contains("缺失或无法确定的细节直接省略"))
            assertTrue(id, instructions.contains("不沿用材料中的缺项说明或免责声明"))
            for (hint in listOf("交付日期还没定", "未决问题", "未决事项", "写清哪一点没定")) {
                assertFalse("$id $hint", instructions.contains(hint))
            }
        }
    }

    @Test fun writingRulesSurviveSkillLoadingAndFinalSubmission() = runBlocking {
        val skill = JournalSkills.tool({ it }) {}
        val result = StructuredResultTool("answer_journal", "回答", AppPrompts.Journal.answer, JsonSchema.obj()) { Unit }
        val names = skill.schema.getJSONObject("properties").getJSONObject("name").getJSONArray("enum")
        for (i in 0 until names.length()) {
            val name = names.getString(i)
            var step = 0
            runTaskAgent(AiConfig(model = "test"), JSONArray(), result, tools = mapOf("skill" to skill),
                maxRequests = 2, request = { _, _, request ->
                    val first = step++ == 0
                    assertTrue(name, request.getString("instructions").contains("禁止添加任何免责声明"))
                    assertTrue(name, request.getString("instructions").contains("缺失或无法确定的细节直接省略"))
                    if (!first) {
                        val input = request.getJSONArray("input")
                        val output = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                        assertEquals(name, output.getString("name"))
                        assertFalse(name, output.getString("content").contains("不代表没去过"))
                        assertFalse(name, output.getString("content").contains("仍未确定的事项"))
                    }
                    val call = JSONObject().put("type", "function_call").put("call_id", "call-$step")
                        .put("name", if (first) "skill" else result.id)
                        .put("arguments", if (first) JSONObject().put("name", name).toString() else "{}")
                    JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
                })
        }
    }

    @Test fun sameQueryReusesEvidenceUntilScopeChanges() = runBlocking {
        val ledger = TaskReceipts()
        var reads = 0
        suspend fun read(id: String, scope: String) = ledger.read(ToolCall(id, "search_journal",
            JSONObject().put("query", "日记")), scope) { JSONObject().put("reads", ++reads) }
        read("1","this_week")
        assertEquals("1",read("2","this_week").getString("previous_call_id"))
        assertEquals(2, read("3","last_week").getInt("reads"))
        ledger.retain(JSONArray().put(JSONObject().put("call_id","1")))
        assertEquals(1, read("4","this_week").getInt("reads"))
        assertEquals(2,reads)
    }

    @Test fun compactedSkillsRemainAvailableWithEvidence() = runBlocking {
        val ledger = TaskReceipts()
        val skill = ToolCall("first","skill",JSONObject().put("name","evidence"))
        ledger.read(skill,"") { JSONObject().put("content","核对原话") }
        assertEquals("already_loaded",ledger.read(skill.copy(id="second"),"date") { error("duplicate") }.getString("status"))
        ledger.retain(JSONArray().put(JSONObject().put("call_id","first")))
        val input = JSONArray()
        ledger.appendTo(input)
        assertTrue(input.toString().contains("核对原话"))
        assertTrue(JournalSkills.instructions("organize_journal").contains("声纹"))
        assertTrue(JournalSkills.instructions("summarize_journal").contains("重复的事实只写一次"))
    }
}
