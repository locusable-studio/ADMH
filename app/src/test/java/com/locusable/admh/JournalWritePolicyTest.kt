package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.application.memory.JournalWritePolicy
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.JournalProposal
import com.locusable.admh.data.memory.JournalReplacement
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
    private val rename = JournalChange(row, "Seminar")
    private val answer = JournalAgent.Answer("preview", emptyList(), "", null, emptyList(), listOf(rename))

    @Test fun everyEditInABatchNeedsAReadAndUnambiguousTarget() {
        fun allowed(turn: JournalTurn, change: JournalChange = rename, unique: Boolean = true,
                    read: Map<String, JournalBlock> = known, full: Map<String, JournalBlock> = known): Boolean {
            val policy = JournalWritePolicy(turn, read, full) { unique }
            return policy.validate("", answer.copy(changes = listOf(change))).autoApplyAllowed
        }
        val turn = JournalTurn("Rename Work to Seminar", true)
        assertTrue(allowed(turn))
        assertFalse(allowed(JournalTurn(turn.question, false)))
        assertFalse(allowed(turn, unique = false))
        assertFalse(allowed(JournalTurn("Rename id12 to Seminar", true), unique = false))
        assertFalse(allowed(turn, full = emptyMap()))
        assertFalse(allowed(turn, read = emptyMap()))
        assertFalse(allowed(turn, read = mapOf(row.id to row.copy(revision = 2))))
        assertFalse(allowed(turn, JournalChange(row, null), full = emptyMap()))
        assertTrue(allowed(JournalTurn("Rename id1 to Seminar", true), unique = false))

        val other = row.copy(id = "id2", title = "Other")
        val batch = answer.copy(changes = listOf(rename, JournalChange(other, null)))
        val both = known + (other.id to other)
        val edits = JournalTurn("Rename Work to Seminar and delete Other", true)
        assertFalse(JournalWritePolicy(edits, both, known) { true }.validate("", batch).autoApplyAllowed)
        val checked = JournalWritePolicy(edits, both, both) { true }.validate("", batch)
        assertTrue(checked.autoApplyAllowed)
        assertTrue(checked.deletion)
    }

    @Test fun preparedChangesMustMatchTheCurrentPlanAndReadSnapshot() = runBlocking {
        val read = known.toMutableMap()
        val policy = JournalWritePolicy(JournalTurn("关联 Work 和林檎", true), read, emptyMap()) { true }
        val tool = ToolDefinition(JsonSchema.obj(), "link") { JSONObject().put("confirmation_id", "plan") }
        val link = policy.guard(mapOf("link_journal_entities" to tool)).getValue("link_journal_entities")
        val args = JSONObject().put("assignments", JSONArray().put(JSONObject().put("block_id", row.id)))
        val proposal = answer.copy(changes = emptyList(), confirmation = JournalProposal("关联", "") { _, _ -> })
        link.execute(args)
        assertFalse(policy.validate("unknown", proposal).autoApplyAllowed)
        read[row.id] = row.copy(revision = 2)
        assertFalse(policy.validate("plan", proposal).autoApplyAllowed)
        link.execute(args)
        assertTrue(policy.validate("plan", proposal).autoApplyAllowed)
        assertFalse(policy.validate("plan", proposal).autoApplyAllowed)
    }

    @Test fun replacementsStillRequireAFullRead() {
        val turn = JournalTurn("Move the Work meeting to 3 PM", true)
        val edit = JournalChange.replace(row, listOf(JournalReplacement("body", "noon", "3 PM", true)))
        val proposal = answer.copy(changes = listOf(edit))
        val missing = JournalWritePolicy(turn, known, emptyMap()) { true }
        assertThrows(IllegalArgumentException::class.java) { missing.validate("", proposal) }
        val policy = JournalWritePolicy(turn, known, known) { true }
        assertEquals(proposal.copy(autoApplyAllowed = true), policy.validate("", proposal))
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
