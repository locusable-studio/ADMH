package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.conversation.ConversationToolStep

@Composable
internal fun ConversationProcess(steps: List<ConversationToolStep>) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEach { step ->
            val result = when (step.status) {
                "" -> appText(R.string.chat_tool_in_progress)
                "error" -> appText(R.string.chat_tool_failed)
                "awaiting_user" -> appText(R.string.chat_tool_awaiting_user)
                else -> step.resultCount?.let { appText(R.string.chat_tool_result_count, it) }
                    ?: appText(R.string.chat_tool_completed)
            }
            Text(
                text = "${toolLabel(step.name)} · $result",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun toolLabel(name: String): String = appText(when (name) {
    "search_memory" -> R.string.chat_tool_search_memory
    "read_memory", "read_memory_context" -> R.string.chat_tool_read_memory
    "search_topics" -> R.string.chat_tool_search_topics
    "read_topic" -> R.string.chat_tool_read_topic
    "search_notes" -> R.string.chat_tool_search_notes
    "read_note" -> R.string.chat_tool_read_note
    "memory_overview" -> R.string.chat_tool_memory_overview
    "recall_conversation" -> R.string.chat_tool_recall_conversation
    "read_long_term_memory" -> R.string.chat_tool_read_long_term_memory
    "search_vocabulary" -> R.string.chat_tool_search_vocabulary
    "change_vocabulary" -> R.string.chat_tool_change_vocabulary
    "apply_changes" -> R.string.chat_tool_apply_changes
    "rename_topic", "update_topic_summary", "dissolve_topic" -> R.string.chat_tool_change_topic
    "set_reminder" -> R.string.chat_tool_set_reminder
    "undo_changes" -> R.string.chat_tool_undo_changes
    "list_changes" -> R.string.chat_tool_list_changes
    "remember_preference" -> R.string.chat_tool_remember_preference
    "ask_user" -> R.string.chat_tool_ask_user
    "skill" -> R.string.chat_tool_skill
    else -> R.string.chat_tool_generic
})
