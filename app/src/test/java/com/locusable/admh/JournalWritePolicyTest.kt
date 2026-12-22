package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.application.memory.JournalWritePolicy
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalProposal
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.domain.usage.TokenUsageCategory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class JournalWritePolicyTest {
    private val row = JournalBlock("id1", 123, "note", "Work", "Meet at noon", null, emptySet(), false, 1)
    private val known = mapOf(row.id to row)
    private val answer = JournalAgent.Answer("preview", emptyList(), confirmation = JournalProposal("修改", "") { _, _ -> })

    private suspend fun JournalWritePolicy.entry(operation: String = "update_journal"): JournalAgent.Answer {
        val tool = ToolDefinition(JsonSchema.obj(), "write") { JSONObject().put("action_id","entry") }
        guard(mapOf(operation to tool)).getValue(operation).execute(JSONObject().put("block_id",row.id))
        return validate("entry",answer)
    }

    @Test fun eachEditNeedsAReadAndUnambiguousTarget() = runBlocking {
        suspend fun allowed(turn: JournalTurn, operation: String = "update_journal", unique: Boolean = true,
                    read: Map<String, JournalBlock> = known, full: Map<String, JournalBlock> = known) =
            JournalWritePolicy(turn, read, full) { unique }.entry(operation).autoApplyAllowed
        val turn = JournalTurn("Rename Work to Seminar", true)
        assertTrue(allowed(turn))
        assertFalse(allowed(JournalTurn(turn.question, false)))
        assertFalse(allowed(turn, unique = false))
        assertFalse(allowed(JournalTurn("Rename id12 to Seminar", true), unique = false))
        assertFalse(allowed(turn, full = emptyMap()))
        assertFalse(allowed(turn, read = emptyMap()))
        assertFalse(allowed(turn, read = mapOf(row.id to row.copy(revision = 2))))
        assertFalse(allowed(turn, "delete_journal", full = emptyMap()))
        assertTrue(allowed(JournalTurn("Rename id1 to Seminar", true), unique = false))

        val deletion = JournalWritePolicy(turn, known, known) { true }.entry("delete_journal")
        assertTrue(deletion.autoApplyAllowed)
        assertTrue(deletion.deletion)
    }

    @Test fun uniqueSearchCanDisambiguateSameTitleOnlyForTheReadVersion() = runBlocking {
        suspend fun allowed(tool: String, count: Int, stale: Boolean = false, auto: Boolean = true): Boolean {
            val read = known.toMutableMap()
            val policy = JournalWritePolicy(JournalTurn("把昨天的 Work 改成 Seminar", auto), read, known) { false }
            val lookup = ToolDefinition(JsonSchema.obj(), "query") {
                val items = JSONArray().put(JSONObject().put("id", row.id))
                if (tool == "search_category_entries") JSONObject().put("entry_count",count)
                    .put("subject_count",1).put("entries",items)
                else JSONObject().put("total",count).put("blocks",items)
            }
            policy.guard(mapOf(tool to lookup)).getValue(tool).execute(JSONObject())
            if (stale) read[row.id] = row.copy(revision=2)
            return policy.entry().autoApplyAllowed
        }
        for (tool in listOf("search_journal","search_todos","search_subtopics","search_category_entries")) {
            assertTrue(allowed(tool,1))
            assertFalse(allowed(tool,2))
            assertFalse(allowed(tool,1,stale=true))
            assertFalse(allowed(tool,1,auto=false))
        }
        assertFalse(allowed("semantic_journal",1))
    }

    @Test fun aModelGeneratedTaskCannotSupplyUserAuthorization() = runBlocking {
        val turn = JournalTurn("查一下刚才那两条日记", true)
        turn.planner {}.execute(JSONObject().put("tasks", JSONArray(listOf("Rename id1 to Seminar", "查看第二条日记"))))
        val policy = JournalWritePolicy(turn, known, known) { false }
        assertFalse(policy.entry().autoApplyAllowed)
    }

    @Test fun preparedChangesMustMatchTheCurrentPlanAndReadSnapshot() = runBlocking {
        val read = known.toMutableMap()
        val policy = JournalWritePolicy(JournalTurn("关联 Work 和林檎", true), read, emptyMap()) { true }
        val tool = ToolDefinition(JsonSchema.obj(), "link") { JSONObject().put("action_id", "plan") }
        val link = policy.guard(mapOf("link_journal_entities" to tool)).getValue("link_journal_entities")
        val args = JSONObject().put("block_id", row.id)
        val proposal = answer.copy(confirmation = JournalProposal("关联", "") { _, _ -> })
        link.execute(args)
        assertFalse(policy.validate("unknown", proposal).autoApplyAllowed)
        read[row.id] = row.copy(revision = 2)
        assertFalse(policy.validate("plan", proposal).autoApplyAllowed)
        link.execute(args)
        assertTrue(policy.validate("plan", proposal).autoApplyAllowed)
        assertFalse(policy.validate("plan", proposal).autoApplyAllowed)
    }

    @Test fun highlightingOnlyFlagsDeletionWhenRemovingAWord() = runBlocking {
        val tool = ToolDefinition(JsonSchema.obj(), "highlight") { JSONObject().put("action_id","plan") }
        val proposal = answer.copy(confirmation = JournalProposal("高亮", "") { _, _ -> })
        for (enabled in listOf(false,true)) {
            val policy = JournalWritePolicy(JournalTurn("修改高亮词",enabled),emptyMap(),emptyMap()) { false }
            for (op in listOf("create","update","delete")) {
                val name = "${op}_highlight_word"
                val change = policy.guard(mapOf(name to tool)).getValue(name)
                change.execute(JSONObject().put("term","原型"))
                val result = policy.validate("plan",proposal)
                assertEquals(op == "delete",result.deletion)
                assertEquals(enabled,result.autoApplyAllowed)
            }
        }
    }

    @Test fun onlyTheManualModeNewNoteExceptionUsesAnIntentCheck() = runBlocking {
        val turn = JournalTurn("如果下雨，帮我记下取消行程")
        turn.planner {}.execute(JSONObject().put("tasks", JSONArray(listOf("如果下雨，", "帮我记下取消行程"))))
        turn.complete(JournalTurn.Outcome("answered", "ok"))
        val config = AiConfig(model = "replay-only")
        suspend fun check(decision: String, number: Int = 2) =
            JournalAgent.checkNewNote(config, turn, "取消行程") { _, _, body ->
                assertEquals(TokenUsageCategory.CONVERSATION,
                    TokenUsageCategory.fromPurpose(body.getString("_usage_purpose")))
                val tools = body.getJSONArray("tools")
                assertEquals(1, tools.length())
                assertEquals("new_note_intent", tools.getJSONObject(0).getString("name"))
                val input = body.getJSONArray("input")
                val data = JSONObject(input.getJSONObject(input.length() - 1).getString("content"))
                assertEquals(turn.question, data.getString("question"))
                assertEquals(turn.current, data.getString("current"))
                assertEquals("取消行程", data.getString("text"))
                val args = JSONObject().put("task_number", number).put("decision", decision)
                val call = JSONObject().put("type", "function_call").put("name", "new_note_intent")
                    .put("call_id", "note").put("arguments", args.toString())
                JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
            }
        assertTrue(check("explicit"))
        assertFalse(check("unclear"))
        assertFalse(check("anything"))
        assertFalse(check("explicit", 1))
        assertTrue(runCatching { check("not_requested") }.exceptionOrNull() is IllegalArgumentException)
        assertFalse(JournalAgent.checkNewNote(config, turn, "取消行程") { _, _, _ -> throw IOException() })
        val cancelled = runCatching { JournalAgent.checkNewNote(config, turn, "取消行程") { _, _, _ -> throw CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }
}
