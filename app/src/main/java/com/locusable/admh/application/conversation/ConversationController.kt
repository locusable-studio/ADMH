package com.locusable.admh.application.conversation

import android.content.Context
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.ConversationHistory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.conversation.AssistantContentState
import com.locusable.admh.domain.conversation.ConversationMessage
import com.locusable.admh.domain.conversation.ClarificationAnswer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal class ConversationController(private val recordsContext: Context) {
    private val historyWindow = MutableStateFlow<Pair<String, Long>?>(null)
    internal val homeAssistantContent = conversationContent()

    internal suspend fun loadOlderMessages(session: String, before: Long) {
        com.locusable.admh.data.session.SessionStore.locked(recordsContext) { db ->
            if (com.locusable.admh.data.session.SessionStore.currentSessionLocked(recordsContext) != session) return@locked
            val previous = historyWindow.value
            if (previous?.first == session && previous.second < before) return@locked
            val page = com.locusable.admh.data.session.ConversationHistory.page(db, session, before = before)
            page.messages.firstOrNull()?.let { historyWindow.value = session to it.position }
        }
    }

    private fun conversationContent() = kotlinx.coroutines.flow.combine(CardRepository.changes,
        ConversationCoordinator.confirmationSessions, ConversationCoordinator.sessionChanges, historyWindow) { _, _, _, window ->
        try {
            val records = CardRepository.list(recordsContext)
            val conversation = ConversationCoordinator.visibleConversation(recordsContext, records)
            val page = ConversationCoordinator.sessionPage(recordsContext, conversation, window?.first, window?.second)
            if (page?.session != null && page.oldest != null && window?.first != page.session)
                historyWindow.value = page.session to page.oldest
            val sessionMessages = (page?.messages ?: ConversationCoordinator.sessionMessages(recordsContext, conversation))
                .map { ConversationMessage(it.text, it.fromUser, it.references, it.key, it.at) }
            val harness = conversation?.agentSessionId?.isNotBlank() == true || sessionMessages.isNotEmpty()
            AssistantContentState(
                conversation,
                conversation?.let { ConversationCoordinator.conversationIssue(recordsContext, it.id) }.orEmpty(),
                confirmationDetails = conversation?.let { ConversationCoordinator.confirmationDetails(recordsContext, it.id) }.orEmpty(),
                loaded = true,
                harness = harness,
                historySession = page?.session,
                oldestMessage = page?.oldest,
                hasOlderMessages = page?.hasOlder == true,
                clarification = conversation?.let { ConversationCoordinator.clarification(recordsContext, it) },
                completedMessages = if (harness) {
                    if (conversation == null) sessionMessages else emptyList()
                } else ConversationCoordinator.messages(recordsContext).map { ConversationMessage(it.text, it.fromUser) },
                conversationMessages = if (harness && conversation == null) emptyList() else if (harness) {
                    val question = conversation?.let { ConversationCoordinator.conversationIssue(recordsContext, it.id) }
                    if (sessionMessages.lastOrNull()?.let { !it.fromUser && it.text == question } == true) sessionMessages.dropLast(1)
                    else sessionMessages
                } else conversation?.let { record ->
                    buildList {
                        ConversationCoordinator.turns(recordsContext, record).forEach { turn ->
                            if (turn.replyTo.isNotBlank()) add(ConversationMessage(turn.replyTo, false))
                            add(ConversationMessage(turn.text, true))
                        }
                    }
                }.orEmpty(),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AssistantContentState(loaded = true, failed = true)
        }
    }

    internal suspend fun cancelTask(record: com.locusable.admh.domain.card.CardRecord) {
        if (record.agentSessionId.isNotBlank()) {
            if (com.locusable.admh.data.session.SessionStore.cancel(recordsContext, record))
                androidx.work.WorkManager.getInstance(recordsContext).cancelUniqueWork("analyze-${record.id}")
        }
        else CardRepository.update(recordsContext, record.id) { it.put("aiState", "cancelled") }
    }
    internal suspend fun sendText(text: String, turnId: String = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}",
        answer: ClarificationAnswer? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        require(text.isNotBlank() && text.length <= 12_000)
        val existing = CardRepository.get(recordsContext, turnId)
        if (existing != null) {
            if (existing.aiState in setOf("pending", "awaiting_model") && !com.locusable.admh.ai.AiSettings.ready(recordsContext))
                com.locusable.admh.data.session.SessionStore.finishInput(recordsContext, existing,
                    com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            else if (existing.aiState == "pending") com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, turnId)
            return@withContext true
        }
        var current = ConversationCoordinator.conversation(recordsContext)
        if (answer != null && (current?.agentSessionId.isNullOrBlank() || current?.aiState != "needs_confirmation"))
            return@withContext false
        if (current?.agentSessionId?.isNotBlank() == true && current.aiState == "pending")
            current = com.locusable.admh.data.session.SessionStore.interruptForInput(recordsContext, current) ?: current
        val id = turnId
        try {
            val saved = if (current?.agentSessionId?.isNotBlank() == true)
                ConversationCoordinator.appendConversation(recordsContext, current.id, current.revision, id, floatArrayOf(0f), text,
                    answer = answer)
            else CardRepository.save(recordsContext, floatArrayOf(0f), text, id,
                com.locusable.admh.ai.AiSettings.ready(recordsContext), harness = true)
            if (saved != null && CardRepository.get(recordsContext, saved)?.aiState == "pending")
                if (com.locusable.admh.ai.AiSettings.ready(recordsContext))
                    com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, saved, replace = true)
                else com.locusable.admh.data.session.SessionStore.finishInput(recordsContext,
                    checkNotNull(CardRepository.get(recordsContext, saved)), com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            else if (saved != null && CardRepository.get(recordsContext, saved)?.aiState == "awaiting_model")
                com.locusable.admh.data.session.SessionStore.finishInput(recordsContext,
                    checkNotNull(CardRepository.get(recordsContext, saved)), com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            if (saved == null && answer == null) current?.let { if (com.locusable.admh.data.session.SessionStore.resumeInterruptedInput(recordsContext, it.id, it.revision))
                com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, it.id, replace = true) }
            saved != null
        } catch (error: Exception) {
            withContext(NonCancellable) {
            if (answer == null) current?.let { if (com.locusable.admh.data.session.SessionStore.resumeInterruptedInput(recordsContext, it.id, it.revision))
                com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, it.id, replace = true) }
            }
            throw error
        }
    }
}
