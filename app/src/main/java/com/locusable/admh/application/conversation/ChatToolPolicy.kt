package com.locusable.admh.application.conversation

import com.locusable.admh.data.session.SessionStore
import org.json.JSONArray

/** Capability admission only. Confirmation and version checks still apply to each admitted write. */
internal class ChatToolPolicy(val allowWrites: Boolean) {
    fun permits(name: String): Boolean = name in readResults || name in conversationControls ||
        (allowWrites && name in writes)

    // An admitted write may rely on reading the complete note or source, not a shortened view.
    fun mayPruneActiveResult(name: String): Boolean = name in readResults &&
        (!allowWrites || (name != "read_note" && name != "read_memory"))

    companion object {
        private val conversationControls = setOf("skill", "ask_user", "update_task", "finish", "cancel_task", "pause_for_budget")
        private val writes = setOf("apply_changes", "undo_changes", "set_reminder", "remember_preference",
            "change_vocabulary", "rename_topic", "update_topic_summary", "dissolve_topic")
        private val readResults = setOf("search_memory", "read_memory", "read_memory_context", "memory_overview",
            "search_topics", "read_topic", "search_notes", "read_note", "list_changes", "recall_conversation",
            "read_long_term_memory", "search_vocabulary")

        fun isWrite(name: String): Boolean = name in writes
    }
}

internal object ChatTurnBudget {
    const val TOOL_ROUNDS = 8
    const val PAGE_SIZE = 12
    // Some compatible providers batch calls despite parallel_tool_calls=false. Leave room for the
    // last accepted batch (up to 16) and the checkpoint before the shared loop's 50-step limit.
    private const val TOOL_EXECUTIONS = 32

    // Only new user input or an explicit resume replenishes the model-round budget.
    fun exhausted(history: JSONArray): Boolean {
        var decisions = 0
        var executions = 0
        for (index in history.length() - 1 downTo 0) {
            val event = history.getJSONObject(index)
            val role = event.optString("role")
            if (role == "user" || event.optBoolean(SessionStore.CHAT_BUDGET_RESUMED)) break
            val repeated = event.optBoolean(SessionStore.REPEATED_MODEL_ROUND)
            if (event.has("requestContext") || event.has("requestContextPosition") || repeated) decisions++
            if (role == "tool" || repeated) executions++
            if (decisions >= TOOL_ROUNDS || executions >= TOOL_EXECUTIONS) return true
        }
        return false
    }
}
