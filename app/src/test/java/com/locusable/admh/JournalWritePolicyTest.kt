package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.application.memory.JournalWritePolicy
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.JournalReplacement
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
    private val rename = JournalChange(row, "Seminar")
    private val answer = JournalAgent.Answer("preview", emptyList(), "", null, emptyList(), listOf(rename))

    @Test fun verifierSeesTheActualOperationAndCompleteOriginalRequest() = runBlocking {
        val turn = JournalTurn("查昨天的日记，然后把 Work 换个名字", true)
        turn.planner {}.execute(JSONObject().put("tasks", JSONArray(listOf("查昨天的日记，然后", "把 Work 换个名字"))))
        turn.complete(JournalTurn.Outcome("answered", "untrusted earlier result"))
        turn.clarify("Seminar")
        val policy = JournalWritePolicy(turn, known, known) { true }
        val reviewed = policy.review("", answer) { data ->
            assertEquals(turn.question, data.getString("question"))
            assertEquals("把 Work 换个名字", data.getString("current"))
            assertEquals(2, data.getInt("task_number"))
            assertEquals("Seminar", data.getString("clarification"))
            assertFalse(data.toString().contains("untrusted earlier result"))
            assertFalse(data.toString().contains("preview"))
            val edit = data.getJSONObject("change").getJSONArray("entries").getJSONObject(0)
            assertEquals("rename", edit.getString("action"))
            assertEquals("Work", edit.getString("title"))
            assertEquals("Seminar", edit.getString("new_title"))
            true
        }
        assertTrue(reviewed.autoApplyAllowed)
        assertFalse(policy.review("", answer) { false }.autoApplyAllowed)
    }

    @Test fun noModelDecisionCanBypassLocalChecks() = runBlocking {
        suspend fun blocked(turn: JournalTurn, change: JournalChange, unique: Boolean = true,
                            read: Map<String, JournalBlock> = known, full: Map<String, JournalBlock> = known) {
            val policy = JournalWritePolicy(turn, read, full) { unique }
            assertFalse(policy.review("", answer.copy(changes = listOf(change))) { error("must not ask") }.autoApplyAllowed)
        }
        val turn = JournalTurn("Rename Work to Seminar", true)
        blocked(JournalTurn(turn.question, false), rename)
        blocked(turn, rename, unique = false)
        blocked(JournalTurn("Rename id12 to Seminar", true), rename, unique = false)
        blocked(turn, rename, full = emptyMap())
        blocked(turn, rename, read = emptyMap())
        blocked(turn, rename, read = mapOf(row.id to row.copy(revision = 2)))
        blocked(turn, JournalChange(row, null), full = emptyMap())
        val byId = JournalWritePolicy(JournalTurn("Rename id1 to Seminar", true), known, known) { false }
        assertTrue(byId.review("", answer) { true }.autoApplyAllowed)
    }

    @Test fun verifierGetsExactFieldDirectionAndScopeAndRequiresFullRead() = runBlocking {
        val turn = JournalTurn("Move the Work meeting to 3 PM", true)
        val edit = JournalChange.replace(row, listOf(JournalReplacement("body", "noon", "3 PM", true)))
        val proposal = answer.copy(changes = listOf(edit))
        val missing = JournalWritePolicy(turn, known, emptyMap()) { true }
        assertTrue(runCatching { missing.review("", proposal) { true } }.exceptionOrNull() is IllegalArgumentException)
        val policy = JournalWritePolicy(turn, known, known) { true }
        val reviewed = policy.review("", proposal) { data ->
            val entry = data.getJSONObject("change").getJSONArray("entries").getJSONObject(0)
            val part = entry.getJSONArray("replacements").getJSONObject(0)
            assertEquals("body", part.getString("field"))
            assertEquals("noon", part.getString("before"))
            assertEquals("3 PM", part.getString("after"))
            assertTrue(part.getBoolean("all"))
            false
        }
        assertFalse(reviewed.autoApplyAllowed)
    }

    @Test fun notesAreCheckedEvenWithTheSwitchOffAndIncludeConditionsOutsideTheTask() = runBlocking {
        val turn = JournalTurn("如果下雨，帮我记下取消行程")
        turn.planner {}.execute(JSONObject().put("tasks", JSONArray(listOf("如果下雨，", "帮我记下取消行程"))))
        turn.complete(JournalTurn.Outcome("answered", "ok"))
        val note = answer.copy(changes = emptyList(), proposal = "取消行程")
        val policy = JournalWritePolicy(turn, emptyMap(), emptyMap()) { false }
        val reviewed = policy.review("", note) { data ->
            assertEquals("如果下雨，帮我记下取消行程", data.getString("question"))
            assertEquals("add_note", data.getJSONObject("change").getString("operation"))
            assertEquals("取消行程", data.getJSONObject("change").getString("text"))
            false
        }
        assertFalse(reviewed.autoApplyAllowed)
    }

    @Test fun onlyAnExplicitMatchingVerdictCanAuthorizeAndCancellationPropagates() = runBlocking {
        val data = JSONObject().put("question", "删除 Work").put("task_number", 1)
            .put("change", JSONObject().put("operation", "edit_entries"))
        val config = AiConfig(model = "replay-only")
        suspend fun check(decision: String, number: Int = 1, operation: String = "edit_entries") =
            JournalAgent.checkWrite(config, data) { _, _, body ->
                assertEquals(TokenUsageCategory.CONVERSATION,
                    TokenUsageCategory.fromPurpose(body.getString("_usage_purpose")))
                val tools = body.getJSONArray("tools")
                assertEquals(1, tools.length())
                assertEquals("check_journal_write", tools.getJSONObject(0).getString("name"))
                val args = JSONObject().put("task_number", number).put("operation", operation).put("decision", decision)
                val call = JSONObject().put("type", "function_call").put("name", "check_journal_write")
                    .put("call_id", "review").put("arguments", args.toString())
                JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
            }
        assertTrue(check("explicit"))
        assertFalse(check("unclear"))
        assertFalse(check("anything"))
        assertFalse(check("explicit", 2))
        assertFalse(check("explicit", operation = "add_note"))
        assertTrue(runCatching { check("not_requested") }.exceptionOrNull() is IllegalArgumentException)
        assertFalse(JournalAgent.checkWrite(config, data) { _, _, _ -> throw IOException() })
        val cancelled = runCatching { JournalAgent.checkWrite(config, data) { _, _, _ -> throw CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }
}
