package com.locusable.admh.ui.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.conversation.ConversationToolStep

@Composable
internal fun ConversationProcess(steps: List<ConversationToolStep>, reasoning: String, running: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val activeStep = steps.lastOrNull()?.takeIf { running && it.status.isBlank() }
    val title = when {
        activeStep != null -> appText(R.string.chat_tool_running, toolLabel(activeStep.name))
        running -> appText(R.string.chat_tools_waiting)
        else -> appText(R.string.chat_tools_finished, steps.size)
    }
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    ProcessDisclosure(title, activeStep?.detail.orEmpty(), expanded) { expanded = !expanded }
    if (expanded) {
        if (!running && reasoning.isNotBlank()) ReasoningSummaryRow(reasoning, running = false)
        Column(Modifier.padding(start = 12.dp)) {
            steps.forEach { step ->
                var stepExpanded by rememberSaveable { mutableStateOf(false) }
                val status = when (step.status) {
                    "" -> appText(R.string.chat_tool_in_progress)
                    "error" -> appText(R.string.chat_tool_failed)
                    "awaiting_user" -> appText(R.string.chat_tool_awaiting_user)
                    else -> appText(R.string.chat_tool_completed)
                }
                ProcessDisclosure(toolLabel(step.name), status, stepExpanded) { stepExpanded = !stepExpanded }
                if (stepExpanded) Column(Modifier.padding(start = 12.dp, bottom = 8.dp)) {
                    if (step.detail.isNotBlank()) Text(step.detail, color = color, style = MaterialTheme.typography.bodySmall)
                    step.resultCount?.let { count ->
                        Text(appText(R.string.chat_tool_result_count, count), color = color, style = MaterialTheme.typography.bodySmall)
                    }
                    if (step.detail.isBlank() && step.resultCount == null) {
                        Text(status, color = color, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun ProcessDisclosure(title: String, detail: String, expanded: Boolean, toggle: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = toggle)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, color = color, style = MaterialTheme.typography.labelMedium)
        if (detail.isNotBlank()) Text(detail, Modifier.weight(1f), color = color,
            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Icon(painterResource(R.drawable.ic_chevron), null,
            Modifier.size(16.dp).rotate(if (expanded) 90f else 0f), tint = color)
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
