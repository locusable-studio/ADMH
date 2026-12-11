package com.locusable.admh.ui.assistant

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.disclosureClick
import com.locusable.admh.domain.conversation.ConversationToolStep

@Composable
private fun ProcessLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier = modifier, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
        style = MaterialTheme.typography.labelMedium)
}

private fun conversationProgressLabel(compactingHistory: Boolean) = appText(
    if (compactingHistory) R.string.conversation_organizing_history else R.string.conversation_processing,
)

@Composable
internal fun ConversationThinking(compactingHistory: Boolean) {
    val opacity = rememberInfiniteTransition(label = "thinking").animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "ellipsis",
    )
    Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        ProcessLabel(conversationProgressLabel(compactingHistory))
        ProcessLabel("…", Modifier.graphicsLayer { alpha = opacity.value })
    }
}

@Composable
internal fun ConversationProcess(
    steps: List<ConversationToolStep>, reasoning: String, running: Boolean,
    expanded: Boolean, compactingHistory: Boolean = false, onToggle: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val color = colors.onSurfaceVariant
    val current = steps.lastOrNull()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("chat-process").disclosureClick(
                appText(if (expanded) R.string.collapse_content else R.string.expand_content), onToggle,
            ),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                if (expanded || current == null) ProcessLabel(appText(R.string.chat_thinking_process))
                else {
                    Text(toolLabel(current.name), style = MaterialTheme.typography.labelLarge)
                    Text(toolStatus(current), style = MaterialTheme.typography.labelMedium, color = statusColor(current))
                }
                if (running && (compactingHistory || current?.status != "")) {
                    ProcessLabel(conversationProgressLabel(compactingHistory))
                }
            }
            Icon(
                painterResource(R.drawable.ic_chevron),
                contentDescription = null,
                modifier = Modifier.size(16.dp).rotate(if (expanded) 90f else 0f),
                tint = color,
            )
        }
        if (!expanded) return@Column
        var reasoningCursor = 0
        steps.forEach { step ->
            val end = (step.reasoningOffset ?: reasoning.length).coerceIn(reasoningCursor, reasoning.length)
            val preceding = reasoning.substring(reasoningCursor, end).trim()
            if (preceding.isNotEmpty()) ReasoningSummaryRow(preceding, running = false, color = color)
            reasoningCursor = end
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(toolLabel(step.name), style = MaterialTheme.typography.labelLarge)
                if (step.detail.isNotBlank()) {
                    Text(step.detail, color = color, style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text(toolStatus(step), style = MaterialTheme.typography.labelMedium, color = statusColor(step))
            }
        }
        val remaining = reasoning.substring(reasoningCursor).trim()
        if (remaining.isNotEmpty()) ReasoningSummaryRow(remaining, running, color)
    }
}

private fun toolStatus(step: ConversationToolStep): String = when (step.status) {
    "" -> appText(R.string.chat_tool_in_progress)
    "skipped" -> appText(R.string.chat_tool_skipped)
    "reused" -> appText(R.string.chat_tool_reused)
    "error", "conflict", "denied" -> appText(R.string.chat_tool_failed)
    "expired" -> appText(R.string.approval_expired)
    "awaiting_user" -> appText(R.string.chat_tool_awaiting_user)
    "cancelled", "rejected" -> appText(R.string.operation_cancelled)
    else -> step.resultCount?.let { appText(R.string.chat_tool_result_count, it) }
        ?: appText(R.string.chat_tool_completed)
}

@Composable
private fun statusColor(step: ConversationToolStep) = when (step.status) {
    "error", "conflict", "denied", "expired" -> MaterialTheme.colorScheme.error
    "", "awaiting_user" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurfaceVariant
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
    "apply_changes", "authorized_changes" -> R.string.chat_tool_apply_changes
    "rename_topic", "update_topic_summary", "dissolve_topic" -> R.string.chat_tool_change_topic
    "set_reminder" -> R.string.chat_tool_set_reminder
    "undo_changes" -> R.string.chat_tool_undo_changes
    "list_changes" -> R.string.chat_tool_list_changes
    "remember_preference" -> R.string.chat_tool_remember_preference
    "ask_user" -> R.string.chat_tool_ask_user
    "skill" -> R.string.chat_tool_skill
    else -> R.string.chat_tool_generic
})
