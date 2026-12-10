package com.locusable.admh.application.conversation

import android.content.Context
import androidx.work.await
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.session.ConversationHistory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.conversation.AssistantContentState
import com.locusable.admh.domain.conversation.ConversationMessage
import com.locusable.admh.domain.conversation.ClarificationAnswer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class ConversationController(private val recordsContext: Context) {
    data class HistoryClear(val inProgress: Boolean = false, val generation: Long = 0L)

    private companion object {
        val mutations = Mutex()
        val clearStates = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<HistoryClear>>()
    }

    private val clearState = clearStates.computeIfAbsent(recordsContext.filesDir.absolutePath) { MutableStateFlow(HistoryClear()) }
    internal val historyClear = clearState.asStateFlow()
    private val historyWindow = MutableStateFlow<Pair<String, Long>?>(null)

    internal suspend fun clearConversation(): Boolean = withContext(NonCancellable) {
        val before = clearState.value
        if (before.inProgress || !clearState.compareAndSet(before, before.copy(inProgress = true))) return@withContext false
        try {
            mutations.withLock {
                val sources = SessionStore.locked(recordsContext, "stop-chat-history") { db ->
                    SessionStore.stopHistoryLocked(recordsContext, db)
                }
                val cancellations = sources.pending.map { IntakeWorker.cancel(recordsContext, it) }
                ChatAgent.stop(recordsContext, sources.sessions)
                cancellations.forEach { it.await() }
                withContext(Dispatchers.IO) {
                    sources.ids.forEach { RecordStorage.deleteSourceFiles(recordsContext, it) }
                }
                SessionStore.locked(recordsContext, "clear-chat-history") { db ->
                    SessionStore.clearHistoryLocked(recordsContext, db, sources.ids)
                }
                historyWindow.value = null
                clearState.update { it.copy(generation = it.generation + 1) }
                ConversationCoordinator.sessionChanges.update { it + 1 }
            }
            true
        } finally {
            clearState.update { it.copy(inProgress = false) }
        }
    }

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
                .map { ConversationMessage(it.text, it.fromUser, it.references, it.key, it.at, it.reasoningSummary, it.toolSteps, it.processId) }
            val canResume = conversation?.aiState == "needs_confirmation" && SessionStore.canResumeChat(recordsContext, conversation)
            val issue = conversation?.let { ConversationCoordinator.conversationIssue(recordsContext, it.id) }.orEmpty()
            val approval = conversation?.let { ConversationCoordinator.operationApproval(recordsContext, it) }
            val clarification = conversation?.let { ConversationCoordinator.clarification(recordsContext, it) }
            val last = sessionMessages.lastOrNull()
            val awaitingQuestion = !canResume && conversation?.aiState == "needs_confirmation" && last?.fromUser == false &&
                last?.text == issue
            val displayedMessages = if (awaitingQuestion && last != null) {
                sessionMessages.dropLast(1) + listOfNotNull(last.takeIf { it.toolSteps.isNotEmpty() || it.reasoningSummary.isNotBlank() }
                    ?.copy(text = ""))
            } else sessionMessages
            AssistantContentState(
                conversation,
                issue,
                canResume = canResume,
                approval = approval,
                loaded = true,
                harness = conversation != null || sessionMessages.isNotEmpty(),
                historySession = page?.session,
                oldestMessage = page?.oldest,
                hasOlderMessages = page?.hasOlder == true,
                completedReplyTo = page?.completedReplyTo,
                clarification = clarification,
                completedMessages = if (conversation == null) displayedMessages else emptyList(),
                conversationMessages = if (conversation == null) emptyList() else displayedMessages,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AssistantContentState(loaded = true, failed = true)
        }
    }

    internal suspend fun cancelTask(record: com.locusable.admh.domain.card.CardRecord): Boolean {
        if (record.agentSessionId.isBlank()) return CardRepository.update(recordsContext, record.id) { it.put("aiState", "cancelled") }
        if (!SessionStore.cancel(recordsContext, record)) return false
        IntakeWorker.cancel(recordsContext, record.id)
        return true
    }

    internal enum class ResumeResult { RESUMED, STALE, MODEL_REQUIRED }

    internal suspend fun resumeTask(record: com.locusable.admh.domain.card.CardRecord): ResumeResult {
        if (!AiSettings.ready(recordsContext)) {
            return if (SessionStore.canResumeChat(recordsContext, record)) ResumeResult.MODEL_REQUIRED else ResumeResult.STALE
        }
        currentCoroutineContext().ensureActive()
        return mutations.withLock {
            withContext(NonCancellable) {
                if (!SessionStore.resumeChat(recordsContext, record)) return@withContext ResumeResult.STALE
                IntakeWorker.enqueue(recordsContext, record.id, replace = true)
                ResumeResult.RESUMED
            }
        }
    }
    internal suspend fun sendText(text: String, turnId: String = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}",
        answer: ClarificationAnswer? = null, generation: Long = historyClear.value.generation,
    ): Boolean = mutations.withLock {
        val state = historyClear.value
        if (state.inProgress || state.generation != generation) return@withLock false
        submitText(text, turnId, answer)
    }

    private suspend fun submitText(text: String, turnId: String, answer: ClarificationAnswer?): Boolean = withContext(Dispatchers.IO) {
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
                    answer = answer, typedInput = true)
            else CardRepository.save(recordsContext, floatArrayOf(0f), text, id,
                com.locusable.admh.ai.AiSettings.ready(recordsContext), harness = true, typedInput = true)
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
