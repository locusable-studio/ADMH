package com.locusable.admh.application.conversation

import android.content.Context
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.SessionCompaction
import com.locusable.admh.application.intake.IntakeWorker
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.session.ConversationHistory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.conversation.AssistantContentState
import com.locusable.admh.domain.conversation.ConversationMessage
import com.locusable.admh.domain.conversation.ClarificationAnswer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal class ConversationController(private val recordsContext: Context) {
    private val historyWindow = MutableStateFlow<Pair<String, Long>?>(null)

    companion object {
        internal const val COMPACT_COMMAND = "/compact session"
    }

    internal suspend fun compactSession(
        model: suspend () -> AiConfig = { AiSettings.load(recordsContext) },
        request: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request,
    ): SessionStore.CompactionResult = SessionStore.compactIdle(recordsContext) { history ->
        val settingsRevision = AiSettings.changes.value
        val config = model()
        val now = System.currentTimeMillis()
        val zone = java.time.ZoneId.systemDefault().id
        SessionCompaction.manual(history, { messages ->
            ChatAgentProtocol.request(config, messages, now, zone, advertisedTools = JSONArray(), finalAnswer = true)
        }, config.chatContextWindow(), ChatToolPolicy::isReadResult) { body ->
            request(config, AiProfile.GENERAL, body)
        }.also { check(AiSettings.changes.value == settingsRevision) }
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
        androidx.work.WorkManager.getInstance(recordsContext).cancelUniqueWork("analyze-${record.id}")
        return true
    }

    internal enum class ResumeResult { RESUMED, STALE, MODEL_REQUIRED }

    internal suspend fun resumeTask(record: com.locusable.admh.domain.card.CardRecord): ResumeResult {
        if (!AiSettings.ready(recordsContext)) {
            return if (SessionStore.canResumeChat(recordsContext, record)) ResumeResult.MODEL_REQUIRED else ResumeResult.STALE
        }
        currentCoroutineContext().ensureActive()
        return withContext(NonCancellable) {
            if (!SessionStore.resumeChat(recordsContext, record)) return@withContext ResumeResult.STALE
            IntakeWorker.enqueue(recordsContext, record.id, replace = true)
            ResumeResult.RESUMED
        }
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
