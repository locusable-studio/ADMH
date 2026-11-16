package com.locusable.cuip.ui.assistant

import com.locusable.cuip.domain.card.CardRecord

internal data class ConversationMessage(val text: String, val fromUser: Boolean,
    val references: List<com.locusable.cuip.domain.conversation.NoteReference> = emptyList())

internal data class AssistantContentState(
    val conversation: CardRecord? = null,
    val issue: String = "",
    val confirmationDetails: String = "",
    val loaded: Boolean = false,
    val failed: Boolean = false,
    val completedMessages: List<ConversationMessage> = emptyList(),
    val conversationMessages: List<ConversationMessage> = emptyList(),
    val harness: Boolean = false,
)
