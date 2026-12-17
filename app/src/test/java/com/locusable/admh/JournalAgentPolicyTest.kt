package com.locusable.admh

import com.locusable.admh.application.agent.TaskReceipts
import com.locusable.admh.application.memory.*
import com.locusable.admh.tools.ToolCall
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalAgentPolicyTest {
    @Test fun onlyExplicitNotesCanBeSavedAutomatically() {
        for (question in listOf("帮我记下护照放在书房", "请帮我记录一下买了药", "把周会决定记下来", "Remember to buy milk"))
            assertTrue(question, directNoteRequest(question))
        for (question in listOf("记录里有什么？", "不要记下这个", "请不要把地址记下来", "记下了什么", "记录哪些内容", "他说帮我记下地址", "我记下的笔记呢", "如果我说记住密码"))
            assertFalse(question, directNoteRequest(question))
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
        assertTrue(JournalSkills.instructions("summarize_journal").contains("只统计一次"))
    }
}
