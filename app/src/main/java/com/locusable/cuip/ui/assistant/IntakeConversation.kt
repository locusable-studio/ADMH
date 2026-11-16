package com.locusable.cuip.ui.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.conversation.ConversationLimit
import com.locusable.cuip.localizedMessage

internal fun clarificationQuestion(issue: String): String {
    if (issue.isNotBlank() && issue !in IntakeReview.issues) return issue
    return appText(when (issue) {
    "time" -> R.string.conversation_question_time
    "amount" -> R.string.conversation_question_amount
    "reference" -> R.string.conversation_question_reference
    else -> R.string.conversation_question_other
})
}

@Composable
internal fun IntakeConversationContent(record: CardRecord, question: String, modifier: Modifier = Modifier,
    confirmationDetails: String = "", messages: List<ConversationMessage> = emptyList(),
    expandedHeight: androidx.compose.ui.unit.Dp = 320.dp,
    expansion: MutableState<Boolean>? = null, onNewConversation: (() -> Unit)? = null,
    onOpenNote: ((String) -> Unit)? = null) {
    val showingAuthorization = record.aiState == "needs_confirmation" && confirmationDetails.isNotBlank()
    val response = if (showingAuthorization) listOf(question, confirmationDetails, appText(R.string.operation_confirm)).joinToString("\n")
        else when (record.aiState) {
            "needs_confirmation" -> question
            "awaiting_model" -> appText(R.string.conversation_model_required)
            "error" -> listOfNotNull(record.aiError.takeIf { it.isNotBlank() }?.let(::localizedMessage),
                appText(R.string.conversation_failed)).joinToString("\n")
            else -> record.aiError.ifBlank { appText(R.string.conversation_processing) }
        }
    ConversationBubbles(messages.ifEmpty { listOf(ConversationMessage(record.text, true)) } +
        ConversationMessage(response, false),
        modifier.testTag("intake-conversation"), expandedHeight, record.id, expansion,
        turnLimit = if (record.harnessSessionId.isNotBlank()) null else ConversationLimit.MAX_TURNS,
        onNewConversation = onNewConversation, onOpenNote = onOpenNote)
}

@Composable
internal fun ConversationBubbles(messages: List<ConversationMessage>,
    modifier: Modifier = Modifier, expandedHeight: androidx.compose.ui.unit.Dp = 320.dp, sessionId: String = "",
    expansion: MutableState<Boolean>? = null, turnLimit: Int? = ConversationLimit.MAX_TURNS,
    onOpenNote: ((String) -> Unit)? = null, onNewConversation: (() -> Unit)? = null) {
    val localExpansion = remember(sessionId) { mutableStateOf(false) }
    var expanded by expansion ?: localExpansion
    val scroll = rememberScrollState()
    val visible = if (expanded) messages else {
        val latestUser = messages.indexOfLast { it.fromUser }
        if (latestUser < 0) messages.takeLast(1) else messages.drop(latestUser)
    }
    LaunchedEffect(messages, expanded, scroll.maxValue) {
        scroll.scrollTo(if (expanded) scroll.maxValue else 0)
    }
    val shape = RoundedCornerShape(20.dp)
    Surface(modifier.fillMaxWidth().keepPanelOpen().clip(shape)
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClickLabel = appText(if (expanded) R.string.collapse_conversation else R.string.expand_conversation)
        ) { expanded = !expanded },
        shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(if (expanded) Modifier.height(expandedHeight) else Modifier.heightIn(max = expandedHeight)) {
            if (onNewConversation != null) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp), horizontalArrangement = Arrangement.End,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    val rounds = messages.count { it.fromUser }
                    Text(if (turnLimit == null) appText(R.string.conversation_rounds, rounds)
                        else appText(if (rounds >= turnLimit) R.string.conversation_turn_limit else R.string.conversation_turn_count,
                            rounds, turnLimit), Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    IconButton(onClick = onNewConversation, modifier = Modifier.size(48.dp)) {
                        com.locusable.cuip.ui.common.AppIcon(R.drawable.ic_new_conversation, appText(R.string.new_conversation))
                    }
                }
            }
            Column(Modifier.weight(1f, fill = false).verticalScroll(scroll).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
            visible.forEach { message ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start) {
                    Surface(Modifier.widthIn(max = 480.dp).fillMaxWidth(0.88f),
                        shape = RoundedCornerShape(16.dp),
                        color = if (message.fromUser) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = if (message.fromUser) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(message.text, Modifier
                            .semantics { if (!message.fromUser) liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodyMedium)
                        if (!message.fromUser && onOpenNote != null) message.references.forEach { reference ->
                            TextButton(onClick = { onOpenNote(reference.id) }, contentPadding = PaddingValues(vertical = 4.dp)) {
                                Text(appText(R.string.open_note_named, reference.label), maxLines = 2,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                        }
                    }
                }
            }
            }
        }
    }
}
