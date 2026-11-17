package com.locusable.admh.application.conversation

import android.content.Context
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.conversation.AssistantContentState
import com.locusable.admh.domain.conversation.ConversationMessage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

internal class ConversationController(private val recordsContext: Context) {
    private val historyWindow = MutableStateFlow<Pair<String, Long>?>(null)
    internal val homeAssistantContent = conversationContent()

    internal suspend fun loadOlderMessages(session: String, before: Long) {
        com.locusable.admh.data.harness.HarnessStore.locked(recordsContext) { db ->
            if (com.locusable.admh.data.harness.HarnessStore.currentSessionLocked(recordsContext) != session) return@locked
            val previous = historyWindow.value
            if (previous?.first == session && previous.second < before) return@locked
            val page = com.locusable.admh.data.harness.ConversationHistory.page(db, session, before = before)
            page.messages.firstOrNull()?.let { historyWindow.value = session to it.position }
        }
    }

    private fun conversationContent() = kotlinx.coroutines.flow.combine(CardRepository.changes,
        ConversationCoordinator.confirmationSessions, ConversationCoordinator.sessionChanges, historyWindow) { _, _, _, window ->
        try {
            ConversationCoordinator.discardClosedConfirmations(recordsContext)
            val records = CardRepository.list(recordsContext)
            val conversation = ConversationCoordinator.visibleConversation(recordsContext, records)
            val page = ConversationCoordinator.harnessPage(recordsContext, conversation, window?.first, window?.second)
            if (page?.session != null && page.oldest != null && window?.first != page.session)
                historyWindow.value = page.session to page.oldest
            val harnessMessages = (page?.messages ?: ConversationCoordinator.harnessMessages(recordsContext, conversation))
                .map { ConversationMessage(it.text, it.fromUser, it.references, it.key, it.at) }
            val harness = conversation?.harnessSessionId?.isNotBlank() == true || harnessMessages.isNotEmpty()
            AssistantContentState(
                conversation,
                conversation?.let { ConversationCoordinator.conversationIssue(recordsContext, it.id) }.orEmpty(),
                confirmationDetails = conversation?.let { ConversationCoordinator.confirmationDetails(recordsContext, it.id) }.orEmpty(),
                loaded = true,
                harness = harness,
                historySession = page?.session,
                oldestMessage = page?.oldest,
                hasOlderMessages = page?.hasOlder == true,
                completedMessages = if (harness) {
                    if (conversation == null) harnessMessages else emptyList()
                } else ConversationCoordinator.messages(recordsContext).map { ConversationMessage(it.text, it.fromUser) },
                conversationMessages = if (harness && conversation == null) emptyList() else if (harness) {
                    val question = conversation?.let { ConversationCoordinator.conversationIssue(recordsContext, it.id) }
                    if (harnessMessages.lastOrNull()?.let { !it.fromUser && it.text == question } == true) harnessMessages.dropLast(1)
                    else harnessMessages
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
        if (record.harnessSessionId.isNotBlank()) {
            if (com.locusable.admh.data.harness.HarnessStore.cancel(recordsContext, record))
                androidx.work.WorkManager.getInstance(recordsContext).cancelUniqueWork("analyze-${record.id}")
        }
        else CardRepository.update(recordsContext, record.id) { it.put("aiState", "cancelled") }
    }
    internal suspend fun sendText(text: String, turnId: String = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"): Boolean = withContext(Dispatchers.IO) {
        require(text.isNotBlank() && text.length <= 12_000)
        val existing = CardRepository.get(recordsContext, turnId)
        if (existing != null) {
            if (existing.aiState in setOf("pending", "awaiting_model") && !com.locusable.admh.ai.AiSettings.ready(recordsContext))
                com.locusable.admh.data.harness.HarnessStore.finishInput(recordsContext, existing,
                    com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            else if (existing.aiState == "pending") com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, turnId)
            return@withContext true
        }
        var current = ConversationCoordinator.conversation(recordsContext)
        if (current?.harnessSessionId?.isNotBlank() == true && current.aiState == "pending")
            current = com.locusable.admh.data.harness.HarnessStore.interruptForInput(recordsContext, current) ?: current
        val id = turnId
        try {
            val saved = if (current?.harnessSessionId?.isNotBlank() == true)
                ConversationCoordinator.appendConversation(recordsContext, current.id, current.revision, id, floatArrayOf(0f), text)
            else CardRepository.save(recordsContext, floatArrayOf(0f), text, id,
                com.locusable.admh.ai.AiSettings.ready(recordsContext), harness = true)
            if (saved != null && CardRepository.get(recordsContext, saved)?.aiState == "pending")
                if (com.locusable.admh.ai.AiSettings.ready(recordsContext))
                    com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, saved, replace = true)
                else com.locusable.admh.data.harness.HarnessStore.finishInput(recordsContext,
                    checkNotNull(CardRepository.get(recordsContext, saved)), com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            else if (saved != null && CardRepository.get(recordsContext, saved)?.aiState == "awaiting_model")
                com.locusable.admh.data.harness.HarnessStore.finishInput(recordsContext,
                    checkNotNull(CardRepository.get(recordsContext, saved)), com.locusable.admh.appText(com.locusable.admh.R.string.chat_ai_setup_required))
            if (saved == null) current?.let { if (com.locusable.admh.data.harness.HarnessStore.resumeInterruptedInput(recordsContext, it.id, it.revision))
                com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, it.id, replace = true) }
            saved != null
        } catch (error: Exception) {
            withContext(NonCancellable) {
            current?.let { if (com.locusable.admh.data.harness.HarnessStore.resumeInterruptedInput(recordsContext, it.id, it.revision))
                com.locusable.admh.application.intake.IntakeWorker.enqueue(recordsContext, it.id, replace = true) }
            }
            throw error
        }
    }
}
