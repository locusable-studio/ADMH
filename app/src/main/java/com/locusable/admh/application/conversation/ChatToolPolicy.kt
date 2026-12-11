package com.locusable.admh.application.conversation

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import org.json.JSONArray
import org.json.JSONObject

internal object ChatToolPolicy {
    private val conversationControls = setOf("skill", "ask_user", "update_task", "finish", "cancel_task", "pause_for_budget")
    private val writes = setOf("apply_changes", "undo_changes", "set_reminder", "remember_preference",
        "change_vocabulary", "rename_topic", "update_topic_summary", "dissolve_topic")
    private val readResults = setOf("search_memory", "read_memory", "memory_overview",
        "search_topics", "read_topic", "search_notes", "read_note", "list_changes", "recall_conversation",
        "read_long_term_memory", "search_vocabulary")

    fun permits(name: String): Boolean = name in readResults || name in conversationControls || isWrite(name)

    fun isWrite(name: String): Boolean = name in writes

    fun dangerousOperationDenied(): ToolResult = ToolResult(JSONObject().put("status", "denied")
        .put("reason", "dangerous_operations_disabled").put("message", appText(R.string.chat_dangerous_operation_skipped)))

    fun unverifiedWriteDenied(): ToolResult = ToolResult(JSONObject().put("status", "denied")
        .put("reason", "unverified_write_scope").put("message", appText(R.string.chat_automatic_write_skipped)))

    fun matchesPreferenceEvidence(db: SQLiteDatabase, sessionId: String, runId: String, evidence: String): Boolean {
        if (evidence.isBlank()) return false
        return db.rawQuery("""
            SELECT json_extract(payload, '$.content'), json_type(payload, '$.clarificationAnswer') FROM harness_event
            WHERE session_id=? AND run_id=? AND json_extract(payload, '$.role')='user' ORDER BY position DESC LIMIT 1
        """.trimIndent(), arrayOf(sessionId, runId)).use {
            it.moveToFirst() && it.isNull(1) && it.getString(0).contains(evidence)
        }
    }

    fun isReadResult(name: String): Boolean = name in readResults

    fun supersededReceipt(name: String, output: JSONObject): Boolean = when (name) {
        "read_memory_context" -> true
        "search_memory", "read_topic" -> output.has("memories") && output.has("next_offset")
        "read_memory" -> output.has("next_offset") && !output.has("excerpt_end")
        else -> false
    }

    fun recallableReceipt(name: String, output: JSONObject): Boolean = name in readResults &&
        name != "recall_conversation" && !supersededReceipt(name, output) &&
        (output.optString("status") == "ok" || name == "read_long_term_memory" && output.has("revision"))

    fun modelEvent(event: JSONObject): JSONObject {
        if (event.optString("role") != "tool") return event
        val name = event.optString("tool")
        val output = runCatching { JSONObject(event.getString("content")) }.getOrNull() ?: JSONObject()
        return if (supersededReceipt(name, output)) JSONObject(event.toString()).put("content", JSONObject()
            .put("status", "unavailable").put("reason", "superseded_read_contract").toString()) else event
    }

    private const val MAX_BLOCKED_RECALLS = 4
    private val failedRecall = setOf("duplicate_recall", "not_a_recall_source")

    fun blockedRecall(result: JSONObject): Boolean = result.optString("reason") in failedRecall

    fun searchNeedsAnswer(history: JSONArray): Boolean {
        var batches = 0
        var reused = false
        var otherResult = false
        for (index in history.length() - 1 downTo 0) {
            val event = history.getJSONObject(index)
            val role = event.optString("role")
            if (role == "user" || event.optBoolean(SessionStore.CHAT_BUDGET_RESUMED)) break
            if (role == "tool") {
                val status = JSONObject(event.getString("content")).optString("status")
                if (status == "reused") reused = true else if (status != "already_loaded") otherResult = true
            } else if (event.has("responseItems") || event.optBoolean(SessionStore.REPEATED_MODEL_ROUND)) {
                if (otherResult || !(reused || event.optBoolean("replayed_topic_read"))) break
                if (++batches == 2) return true
                reused = false
            }
        }
        return false
    }

    fun recallNeedsAnswer(history: JSONArray): Boolean {
        var blocked = 0
        for (index in history.length() - 1 downTo 0) {
            val event = history.getJSONObject(index)
            val role = event.optString("role")
            if (role == "user" || event.optBoolean(SessionStore.CHAT_BUDGET_RESUMED)) break
            if (role != "tool") continue
            if (event.optString("tool") != "recall_conversation" || !blockedRecall(JSONObject(event.getString("content")))) break
            if (++blocked >= MAX_BLOCKED_RECALLS) return true
        }
        return false
    }
}

internal class AutomaticWriteScope private constructor(private val directive: String) {
    private fun operand(vararg prefixes: String): String? = prefixes.firstOrNull {
        directive.startsWith(it, ignoreCase = true)
    }?.let { directive.drop(it.length).trim() }

    fun literal(prefixes: List<String>, value: String, delimited: Boolean = false): Boolean = value.isNotBlank() &&
        operand(*prefixes.toTypedArray())?.let {
            val hasDelimiter = it.startsWith(':') || it.startsWith('：')
            (!delimited || hasDelimiter) && unquote(if (hasDelimiter) it.drop(1).trim() else it) == value
        } == true

    fun targets(prefixes: List<String>, names: List<Set<String>>, value: String? = null): Boolean {
        val operand = operand(*prefixes.toTypedArray()) ?: return false
        val (target, requested) = if (value == null) operand to null else {
            val parts = operand.split(Regex("改为|改成|更新为|：|: | to "), limit = 2)
            if (parts.size != 2) return false
            parts[0] to unquote(parts[1].trim())
        }
        if (requested != value) return false
        val selected = target.trim().split(Regex("、|，|,| and ")).map { unquote(it.trim()) }
        return names.isNotEmpty() && selected.size == names.size && selected.distinct().size == names.size &&
            selected.all { name -> name.isNotEmpty() && names.count { name in it } == 1 } &&
            names.all { aliases -> selected.count { it in aliases } == 1 }
    }

    private fun unquote(text: String): String = text.removeSurrounding("「", "」")
        .removeSurrounding("“", "”").removeSurrounding("\"")

    companion object {
        fun read(db: SQLiteDatabase, runId: String): AutomaticWriteScope {
            val userText = db.rawQuery("""
                SELECT json_extract(payload, '$.content'), json_type(payload, '$.clarificationAnswer') FROM harness_event
                WHERE run_id=? AND json_extract(payload, '$.role')='user' ORDER BY position DESC LIMIT 1
            """.trimIndent(), arrayOf(runId)).use {
                if (it.moveToFirst() && it.isNull(1)) it.getString(0).orEmpty() else ""
            }
            var directive = userText.trim()
            for (prefix in listOf("请", "帮我", "please ")) {
                if (directive.startsWith(prefix, ignoreCase = true)) directive = directive.drop(prefix.length).trimStart()
            }
            return AutomaticWriteScope(directive)
        }
    }
}

internal object ChatTurnBudget {
    const val TOOL_ROUNDS = 64
    const val PAGE_SIZE = 12
    const val TOOL_EXECUTIONS = 256
    // An accepted provider batch must have room to finish before the summary checkpoint.
    const val LOOP_STEP_LIMIT = TOOL_EXECUTIONS + SessionStore.MAX_CALLS_PER_DECISION + 1

    data class Usage(val decisions: Int, val executions: Int) {
        val exhausted: Boolean get() = decisions >= TOOL_ROUNDS || executions >= TOOL_EXECUTIONS
    }

    // Only new user input or an explicit resume replenishes the budget.
    fun usage(history: JSONArray): Usage {
        var decisions = 0
        var executions = 0
        for (index in history.length() - 1 downTo 0) {
            val event = history.getJSONObject(index)
            val role = event.optString("role")
            if (role == "user" || event.optBoolean(SessionStore.CHAT_BUDGET_RESUMED)) break
            val repeated = event.optBoolean(SessionStore.REPEATED_MODEL_ROUND)
            if (event.has("requestContext") || event.has("requestContextPosition") || repeated) decisions++
            if (role == "tool" || repeated) executions++
        }
        return Usage(decisions, executions)
    }
}
