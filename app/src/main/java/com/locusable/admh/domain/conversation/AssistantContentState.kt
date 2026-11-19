package com.locusable.admh.domain.conversation

import com.locusable.admh.domain.card.CardRecord

internal data class ConversationMessage(val text: String, val fromUser: Boolean,
    val references: List<com.locusable.admh.domain.conversation.NoteReference> = emptyList(), val key: String = "", val at: Long = 0L)

internal data class ClarificationPrompt(val id: String, val options: List<String>)
internal data class ClarificationAnswer(val questionId: String, val selected: Boolean)

internal data class AssistantContentState(
    val conversation: CardRecord? = null,
    val issue: String = "",
    val confirmationDetails: String = "",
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
)
