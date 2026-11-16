package com.locusable.admh.ui.assistant

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.speech.MAX_RECORDING_MILLIS
import com.locusable.admh.speech.MicrophoneCapture
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.RecordingDraft
import com.locusable.admh.speech.SenseVoiceEngine
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.speech.SpeechSegmenter
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

private val completionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

sealed interface VoiceState {
    data object Idle : VoiceState
    data class Recording(val elapsedMillis: Long) : VoiceState {
        val remainingSeconds: Int get() = ((MAX_RECORDING_MILLIS - elapsedMillis).coerceAtLeast(0) + 999).div(1000).toInt()
        val remainingFraction: Float get() = (1f - elapsedMillis.toFloat() / MAX_RECORDING_MILLIS).coerceIn(0f, 1f)
    }
    data object Transcribing : VoiceState
    data object Saving : VoiceState
    data class Result(val text: String) : VoiceState
    data class Empty(val message: String) : VoiceState
    data class Failed(val message: String) : VoiceState
}

class VoiceViewModel internal constructor(application: Application, private val recordsContext: Context) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, application)

    internal fun closeConfirmationSession() {
        ConversationCoordinator.endConfirmationSession()
        completionScope.launch { ConversationCoordinator.discardClosedConfirmations(recordsContext) }
    }

    private var presentation = 0L
    private var usesHarness = true

    internal fun closeAssistant() {
        stop()
        presentation++
        mutableState.value = VoiceState.Idle
        mutableDraft.value = ""
        mutableLevel.value = 0f
        if (!usesHarness) {
            ConversationCoordinator.closeConversation(recordsContext)
            closeConfirmationSession()
        }
    }

    internal fun startNewConversation() {
        cancelRecording()
        closeAssistant()
        ConversationCoordinator.closeConversation(recordsContext)
        usesHarness = false
    }

    val models = SpeechModelStore.get(application)
    internal val recordings = CardRepository.changes.map { CardRepository.list(recordsContext) }
    private val historyWindow = MutableStateFlow<Pair<String, Long>?>(null)
    internal val assistantContent = conversationContent(false)
    internal val homeAssistantContent = conversationContent(true)

    internal suspend fun loadOlderMessages(session: String, before: Long) {
        com.locusable.admh.data.harness.HarnessStore.locked(recordsContext) { db ->
            if (com.locusable.admh.data.harness.HarnessStore.currentSessionLocked(recordsContext) != session) return@locked
            val previous = historyWindow.value
            if (previous?.first == session && previous.second < before) return@locked
            val page = com.locusable.admh.data.harness.ConversationHistory.page(db, session, before = before)
            page.messages.firstOrNull()?.let { historyWindow.value = session to it.position }
        }
    }

    private fun conversationContent(paged: Boolean) = kotlinx.coroutines.flow.combine(CardRepository.changes,
        ConversationCoordinator.confirmationSessions, ConversationCoordinator.sessionChanges, historyWindow) { _, _, _, window ->
        try {
            ConversationCoordinator.discardClosedConfirmations(recordsContext)
            val records = CardRepository.list(recordsContext)
            val conversation = ConversationCoordinator.visibleConversation(recordsContext, records)
            val page = if (paged) ConversationCoordinator.harnessPage(recordsContext, conversation, window?.first, window?.second) else null
            if (paged && page?.session != null && page.oldest != null && window?.first != page.session)
                historyWindow.value = page.session to page.oldest
            val harnessMessages = (page?.messages ?: ConversationCoordinator.harnessMessages(recordsContext, conversation))
                .map { ConversationMessage(it.text, it.fromUser, it.references, it.key) }
            val harness = conversation?.harnessSessionId?.isNotBlank() == true || harnessMessages.isNotEmpty()
            usesHarness = harness || (recording?.isCompleted == false && usesHarness)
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

    internal suspend fun confirmationDeadline(id: String) = ConversationCoordinator.confirmationDeadline(recordsContext, id)
    internal suspend fun expireConfirmations() = ConversationCoordinator.discardClosedConfirmations(recordsContext)
    internal suspend fun setRecordColor(id: String, color: Int) = CardRepository.setColor(recordsContext, id, color)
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
    private val mutableState = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state = mutableState.asStateFlow()
    private val mutableLevel = MutableStateFlow(0f)
    val level = mutableLevel.asStateFlow()
    private val mutableDraft = MutableStateFlow("")
    val draft = mutableDraft.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    internal val busy = mutableBusy.asStateFlow()
    private var recording: Job? = null
    private val stopRequested = AtomicBoolean(false)
    private val cancelRequested = AtomicBoolean(false)

    fun permissionDenied() {
        mutableState.value = VoiceState.Failed("麦克风权限未开启，请在应用设置中开启。")
    }

    fun start() {
        if (recording?.isCompleted == false || models.state.value != ModelState.Ready) return
        if (ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissionDenied()
            return
        }
        cancelRequested.set(false)
        stopRequested.set(false)
        mutableDraft.value = ""
        mutableLevel.value = 0f
        mutableState.value = VoiceState.Recording(0)
        viewModelScope.launch {
            try { SenseVoiceEngine.prepare(models) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
            catch (_: LinkageError) { }
        }
        mutableBusy.value = true
        val currentPresentation = presentation
        recording = completionScope.launch {
            var recordedSamples = FloatArray(0)
            var draft: RecordingDraft? = null
            try {
                val conversation = ConversationCoordinator.conversation(recordsContext)
                usesHarness = conversation == null || conversation.harnessSessionId.isNotBlank()
                if (conversation?.aiState in setOf("pending", "awaiting_model") && conversation?.harnessSessionId.isNullOrBlank()) {
                    if (currentPresentation == presentation) mutableState.value = VoiceState.Idle
                    return@launch
                }
                if (currentPresentation != presentation) return@launch
                val session = withContext(NonCancellable) {
                    RecordingDraft.begin(recordsContext, conversation).also { draft = it }
                }
                ensureActive()
                recordedSamples = withContext(Dispatchers.IO) { MicrophoneCapture.capture(getApplication(), session, session.isFollowup, stopRequested,
                    onLevel = { if (currentPresentation == presentation) mutableLevel.value = it },
                    onElapsed = { if (!stopRequested.get() && currentPresentation == presentation) mutableState.value = VoiceState.Recording(it) }) }
                ensureActive()
                if (recordedSamples.isNotEmpty() && currentPresentation == presentation) mutableState.value = VoiceState.Transcribing
                val speech = withContext(Dispatchers.IO) {
                    SpeechSegmenter.create(getApplication()).use { detector ->
                        detector.accept(recordedSamples, recordedSamples.size)
                        detector.finish(recordedSamples.size)
                    }
                }
                val text = if (speech == null) "" else session.recognize(recordedSamples.copyOfRange(speech.start, speech.end)) {
                    SenseVoiceEngine.transcribe(models, it)
                }
                if (recordedSamples.isEmpty() || !hasTranscriptContent(text)) {
                    withContext(Dispatchers.IO) { session.resumeInterrupted(recordsContext); session.discard() }
                    if (currentPresentation == presentation) mutableState.value = VoiceState.Empty("未识别到有效内容，本次未保存。")
                    return@launch
                }
                ensureActive()
                if (currentPresentation == presentation) mutableDraft.value = text
                if (currentPresentation == presentation) mutableState.value = VoiceState.Saving
                val savedId = withContext(Dispatchers.IO) { session.save(recordsContext, recordedSamples, text) }
                if (currentPresentation == presentation) mutableState.value = if (savedId == null) VoiceState.Empty("未识别到文字，本次未保存。") else VoiceState.Result(text)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (currentPresentation == presentation) mutableState.value = VoiceState.Failed(if (draft != null) "录音未完成，草稿已保留，将自动重试。" else error.message ?: "无法开始录音，请重试")
            } catch (_: LinkageError) {
                if (currentPresentation == presentation) mutableState.value = VoiceState.Failed("无法加载识别引擎，请重新安装应用")
            } finally {
                try {
                    draft?.let { session ->
                        try {
                            if (cancelRequested.get()) withContext(NonCancellable + Dispatchers.IO) { session.resumeInterrupted(recordsContext); session.discard() }
                        } finally { RecordingDraft.release(session.id) }
                    }
                } finally { mutableBusy.value = false }
            }
        }
    }

    fun stop() {
        if (mutableState.value is VoiceState.Recording) {
            stopRequested.set(true)
            mutableState.value = VoiceState.Transcribing
        }
    }

    fun cancelRecording() {
        if (mutableState.value is VoiceState.Recording || mutableState.value == VoiceState.Transcribing) {
            cancelRequested.set(true)
            stopRequested.set(true)
            recording?.cancel()
            mutableDraft.value = ""
            mutableLevel.value = 0f
            mutableState.value = VoiceState.Empty("本次录音已取消")
        }
    }


}
