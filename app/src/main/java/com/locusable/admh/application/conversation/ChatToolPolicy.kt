package com.locusable.admh.application.conversation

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
    private val readResults = setOf("search_memory", "read_memory", "read_memory_context", "memory_overview",
        "search_topics", "read_topic", "search_notes", "read_note", "list_changes", "recall_conversation",
        "read_long_term_memory", "search_vocabulary")

    fun permits(name: String): Boolean = name in readResults || name in conversationControls || isWrite(name)

    fun isWrite(name: String): Boolean = name in writes

    fun dangerousOperationDenied(): ToolResult = ToolResult(JSONObject().put("status", "denied")
        .put("reason", "dangerous_operations_disabled").put("message", appText(R.string.chat_dangerous_operation_skipped)))

    fun isReadResult(name: String): Boolean = name in readResults

    private const val MAX_BLOCKED_RECALLS = 4
    private val failedRecall = setOf("duplicate_recall", "not_a_recall_source")

    fun blockedRecall(result: JSONObject): Boolean = result.optString("reason") in failedRecall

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
