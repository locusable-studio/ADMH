package com.locusable.admh.domain.conversation

import com.locusable.admh.domain.card.CardRecord

internal data class ConversationMessage(val text: String, val fromUser: Boolean,
    val references: List<com.locusable.admh.domain.conversation.NoteReference> = emptyList(), val key: String = "",
    val at: Long = 0L, val reasoningSummary: String = "", val toolSteps: List<ConversationToolStep> = emptyList(), val processId: String = "")

internal fun userTurnKey(turnId: String) = "turn:$turnId"

internal data class ClarificationQuestion(val question: String, val detail: String = "", val options: List<String> = emptyList(),
    val multiple: Boolean = false)
internal data class ClarificationPrompt(val id: String, val options: List<String>,
    val questions: List<ClarificationQuestion> = emptyList())
internal data class QuestionReply(val selected: List<String> = emptyList(), val custom: String = "", val skipped: Boolean = false)
internal data class ClarificationAnswer(val questionId: String, val selected: Boolean, val approve: Boolean? = null, val replies: List<QuestionReply>? = null)

internal data class OperationApproval(val id: String, val changes: List<String>, val expiresAt: Long)

internal data class AssistantContentState(
    val conversation: CardRecord? = null,
    val issue: String = "",
    val approval: OperationApproval? = null,
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val completedMessages: List<ConversationMessage> = emptyList(),
    val conversationMessages: List<ConversationMessage> = emptyList(),
    val harness: Boolean = false,
    val historySession: String? = null,
    val oldestMessage: Long? = null,
    val hasOlderMessages: Boolean = false,
    val clarification: ClarificationPrompt? = null,
    val completedReplyTo: Long? = null,
    val canResume: Boolean = false,
)
