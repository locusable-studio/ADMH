package com.locusable.admh.ui.assistant

import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ConversationMessage
import com.locusable.admh.domain.conversation.AssistantContentState
import com.locusable.admh.domain.conversation.ClarificationAnswer
import com.locusable.admh.domain.conversation.QuestionReply

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.locusable.admh.data.settings.ChatReasoningPreferences
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.application.conversation.ConversationController.ResumeResult
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.ConversationMemoryDialog
import com.locusable.admh.ui.settings.SettingsPageTitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.distinctUntilChanged

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentHomeScreen(voice: ConversationViewModel, padding: PaddingValues, onOpenSettings: () -> Unit,
    onOpenNotes: () -> Unit, onOpenMemories: () -> Unit,
    onCapture: (Boolean) -> Unit, onOpenPrerequisite: (String) -> Unit = { onOpenSettings() }) {
    val content by voice.homeAssistantContent.collectAsState(initial = AssistantContentState())
    val chatPreviews by voice.chatPreviews.collectAsState(initial = emptyList())
    val outgoingMessages by voice.outgoingMessages.collectAsState()
    val showReasoning = ChatReasoningPreferences.rememberEnabled()
    val capture by AmbientRecorder.state.collectAsState()
    val typing = WindowInsets.isImeVisible
    val context = androidx.compose.ui.platform.LocalContext.current
    val view = LocalView.current
    val speechState by voice.models.state.collectAsState()
    val enrolling by com.locusable.admh.speaker.SpeakerEnrollment.active.collectAsState()
    val requiredPermissions = com.locusable.admh.ui.settings.rememberCapturePermissions()
    val captureAllowed = remember(capture.engaged, speechState, enrolling, requiredPermissions) {
        com.locusable.admh.capture.canToggleMemoryCapture(context)
    }
    var input by rememberSaveable { mutableStateOf("") }
    var showLongTermMemory by rememberSaveable { mutableStateOf(false) }
    if (showLongTermMemory) ConversationMemoryDialog { showLongTermMemory = false }
    var inputQuestionId by rememberSaveable { mutableStateOf<String?>(null) }
    var inputId by rememberSaveable { mutableStateOf("${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}") }
    var voiceInputOpen by remember { mutableStateOf(false) }
    var voiceFinishRequested by remember { mutableStateOf(false) }
    val closeVoiceInput: () -> Unit = { voiceInputOpen = false }
    androidx.activity.compose.BackHandler(voiceInputOpen && !typing, onBack = closeVoiceInput)
    val sendInteractions = remember { MutableInteractionSource() }
    LaunchedEffect(sendInteractions) {
        sendInteractions.interactions.collect { interaction ->
            if (voiceInputOpen && !voiceFinishRequested) {
                when (interaction) {
                    is PressInteraction.Release -> voiceFinishRequested = true
                    is PressInteraction.Cancel -> closeVoiceInput()
                }
            }
        }
    }
    var sendingAnswer by remember { mutableStateOf(false) }
    val sending by remember(voice) { derivedStateOf { sendingAnswer || outgoingMessages.any { it.delivery == ChatDelivery.SAVING } } }
    var voiceError by remember { mutableStateOf<String?>(null) }
    var sendFailed by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var taskActionError by remember { mutableStateOf<Int?>(null) }
    var sentTurnAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(sentTurnAt, content.completedReplyTo) {
        if (sentTurnAt != null && sentTurnAt == content.completedReplyTo) {
            sentTurnAt = null
            vibrateChatFeedback(context, view, durationMillis = 48)
        }
    }
    val scope = rememberCoroutineScope()
    var expandedProcesses by rememberSaveable(content.historySession) { mutableStateOf(arrayListOf<String>()) }
    val current = content.conversation
    val running = current?.aiState == "pending"
    val approval = content.approval
    val questionnaire = content.clarification?.takeIf { it.questions.isNotEmpty() }
    val canResume = content.canResume
    val showVoiceStatus = voiceInputOpen && approval == null && questionnaire == null && !canResume
    LaunchedEffect(approval?.id, questionnaire?.id, canResume) {
        if (approval != null || questionnaire != null || canResume) closeVoiceInput()
    }
    val draft = if (running) chatPreviews.firstOrNull {
        it.sourceId == current.id && it.revision == current.revision
    } else null
    val preview = draft?.text?.takeIf(String::isNotBlank)
    val liveReasoning = draft?.reasoningSummary.orEmpty().takeIf { showReasoning && it.isNotBlank() }
    val liveToolSteps = draft?.toolSteps.orEmpty()
    val status = when (current?.aiState) {
        "pending" -> preview.orEmpty()
        "needs_confirmation" -> "".takeIf { approval == null && questionnaire == null && !canResume &&
            content.clarification?.options?.isNotEmpty() == true }
        else -> null
    }
    val storedMessages = content.completedMessages + content.conversationMessages
    val storedKeys = storedMessages.mapTo(hashSetOf()) { it.key }
    val localMessages = outgoingMessages.filterNot { it.key in storedKeys }.associateBy { it.key }
    LaunchedEffect(outgoingMessages, storedKeys) {
        if (outgoingMessages.any { it.key in storedKeys && it.delivery != ChatDelivery.SAVING }) {
            voice.acknowledgeMessages(storedKeys)
        }
    }
    val messages = buildList {
        addAll(storedMessages)
        for ((key, outgoing) in localMessages) {
            add(indexOfLast { it.at <= outgoing.at } + 1, ConversationMessage(outgoing.text, true, key = key, at = outgoing.at))
        }
        if (status != null && current != null) add(ConversationMessage(status, false, key = "status:${current.id}",
            reasoningSummary = liveReasoning.orEmpty(), toolSteps = liveToolSteps,
            processId = "${current.id}:${current.revision}"))
    }
    val scroll = remember { androidx.compose.foundation.lazy.LazyListState() }
    val showScrollToBottom by remember { derivedStateOf { scroll.canScrollBackward } }
    val messageKeys = messages.mapIndexed { index, message -> message.key.ifBlank { "message:$index" } }
    val messageIndices = messageKeys.withIndex().associate { it.value to it.index }
    var followSentConversation by remember { mutableStateOf(false) }
    LaunchedEffect(scroll) {
        scroll.interactionSource.interactions.collect { interaction ->
            if (interaction is androidx.compose.foundation.interaction.DragInteraction.Start) {
                followSentConversation = false
            }
        }
    }
    LaunchedEffect(followSentConversation, messageKeys, messages.lastOrNull()?.text, typing) {
        if (followSentConversation) scroll.scrollToItem(0)
    }
    LaunchedEffect(content.historySession, content.oldestMessage, content.hasOlderMessages) {
        val session = content.historySession ?: return@LaunchedEffect
        val before = content.oldestMessage ?: return@LaunchedEffect
        if (!content.hasOlderMessages) return@LaunchedEffect
        snapshotFlow {
            val index = scroll.layoutInfo.visibleItemsInfo.minOfOrNull { messageIndices[it.key] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE
            scroll.isScrollInProgress && index < 5
        }.distinctUntilChanged().filter { it }.collect {
            try { voice.loadOlderMessages(session, before) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }
    fun endTask(record: CardRecord) {
        if (sending || cancelling) return
        closeVoiceInput()
        cancelling = true
        taskActionError = null
        scope.launch {
            try {
                if (voice.cancelTask(record)) {
                    // Keep the draft, but detach it from the terminated question.
                    inputQuestionId = null
                    inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
                } else taskActionError = R.string.chat_end_failed
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { taskActionError = R.string.chat_end_failed }
            finally { cancelling = false }
        }
    }

    fun followTurn(at: Long?) {
        vibrateChatFeedback(context, view, durationMillis = 32)
        sentTurnAt = at
        followSentConversation = true
    }

    fun clearDraft() {
        input = ""
        inputQuestionId = null
        inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
    }

    fun send(option: String? = null, approve: Boolean? = null, replies: List<QuestionReply>? = null) {
        if (!content.loaded || sending || cancelling || (voiceInputOpen && approve == null && replies == null)) return
        if (running || canResume) return
        if ((approval == null) != (approve == null) || (questionnaire == null) != (replies == null)) return
        val text = when (approve) {
            true -> appText(R.string.approval_execute)
            false -> appText(R.string.cancel)
            null -> if (questionnaire != null && replies != null) {
                questionnaire.questions.zip(replies).joinToString("\n\n") { (question, reply) ->
                    val response = if (reply.skipped) appText(R.string.question_skipped)
                        else (reply.selected + listOfNotNull(reply.custom.trim().takeIf(String::isNotEmpty))).joinToString("\n")
                    "${question.question}\n\n$response"
                }
            } else option ?: input.trim()
        }
        if (text.isBlank()) return
        val questionId = if (approve != null) approval?.id ?: return
            else if (replies != null) questionnaire?.id ?: return
            else if (option != null) content.clarification?.id ?: return
            else inputQuestionId ?: content.clarification?.id
        val answer = questionId?.let { ClarificationAnswer(it, selected = option != null || approve != null, approve = approve, replies = replies) }
        val fromDraft = option == null && approve == null && replies == null
        sendFailed = false
        taskActionError = null
        if (answer == null) {
            val at = voice.sendMessage(text) ?: return
            clearDraft()
            followTurn(at)
            return
        }
        val turnId = if (fromDraft) inputId else "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
        sendingAnswer = true
        scope.launch {
            try {
                if (voice.sendText(text, turnId, answer)) {
                    followTurn(turnId.substringBefore('-').toLongOrNull())
                    if (fromDraft) clearDraft()
                } else sendFailed = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { sendFailed = true }
            finally { sendingAnswer = false }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val zone = java.time.ZoneId.systemDefault()
        val locale = com.locusable.admh.AppLanguage.locale()
        val dateFormat = remember(locale) {
            java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale)
        }
        val timeFormat = remember(locale) {
            java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(locale)
        }
        val inputLines = if (maxHeight < 360.dp) 2 else 4
        val compactComposer = typing && maxHeight < 220.dp
        val clarificationMaxHeight = maxHeight * 0.8f
        val approvalListHeight = maxHeight * 0.5f
        Column(Modifier.fillMaxSize().testTag("agent-home"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!compactComposer) SettingsPageTitle(appText(R.string.app_name), actions = {
                IconButton(onClick = { closeVoiceInput(); showLongTermMemory = true }) {
                    AppIcon(R.drawable.ic_ai, appText(R.string.long_term_memory))
                }
                IconButton(onClick = { closeVoiceInput(); onOpenSettings() }) {
                    AppIcon(R.drawable.ic_settings, appText(R.string.settings))
                }
            })
            if (!typing) {
                com.locusable.admh.ui.settings.ModelUpdateNotice(voice.models) {
                    closeVoiceInput()
                    onOpenPrerequisite("模型设置")
                }
                com.locusable.admh.ui.settings.CapturePrerequisites(
                    speechMissing = speechState != com.locusable.admh.speech.ModelState.Ready && !voice.models.updateAvailable,
                    permissions = requiredPermissions, onOpen = { page ->
                        closeVoiceInput()
                        onOpenPrerequisite(page)
                    },
                )
            }
            if (!typing) Surface(
                Modifier.fillMaxWidth(),
                shape = com.locusable.admh.ui.components.AppShapes.container,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val status = appText(capture.status)
                    Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                        Text(if (typing) status else appText(R.string.memory_capture_label), style = MaterialTheme.typography.titleMedium)
                        if (!typing) Text(status, style = MaterialTheme.typography.labelMedium,
                            color = if (capture.recording) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(capture.engaged, onCheckedChange = onCapture,
                        enabled = captureAllowed && !capture.stopping,
                        modifier = Modifier.semantics { contentDescription = appText(R.string.memory_capture_label) })
                }
            }
            if (!typing) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeNavigationButton(appText(R.string.all_day_memory), R.drawable.ic_mic, Modifier.weight(1f)) {
                    closeVoiceInput()
                    onOpenMemories()
                }
                HomeNavigationButton(appText(R.string.note_cards), R.drawable.ic_note, Modifier.weight(1f)) {
                    closeVoiceInput()
                    onOpenNotes()
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = scroll,
                    reverseLayout = true,
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (messages.isEmpty()) item(key = "empty") {
                        com.locusable.admh.ui.components.AppEmptyState(appText(R.string.memory_chat_title))
                    }
                    itemsIndexed(messages.asReversed(), key = { index, _ -> messageKeys[messageKeys.lastIndex - index] }) { index, message ->
                        val timestamp = message.at.takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
                        val previous = messages.getOrNull(messages.lastIndex - index - 1)?.at
                            ?.takeIf { it > 0 }?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
                        Column(
                            Modifier.fillMaxWidth(),
                            horizontalAlignment = if (message.fromUser) Alignment.End else Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (timestamp != null && timestamp.toLocalDate() != previous) {
                                Text(timestamp.format(dateFormat),
                                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val processRunning = running && message.key == "status:${current?.id}"
                            val reasoning = message.reasoningSummary.takeIf { showReasoning && !message.fromUser }.orEmpty()
                            if (processRunning && message.text.isBlank() && reasoning.isBlank() && message.toolSteps.isEmpty()) {
                                ConversationThinking()
                            }
                            if (reasoning.isNotBlank() || message.toolSteps.isNotEmpty()) {
                                val processId = message.processId.ifBlank { messageKeys[messageKeys.lastIndex - index] }
                                val expanded = processId in expandedProcesses
                                ConversationProcess(message.toolSteps, reasoning, processRunning, expanded) {
                                    expandedProcesses = ArrayList(expandedProcesses).apply {
                                        if (expanded) remove(processId) else add(processId)
                                    }
                                }
                            }
                            if (message.text.isNotBlank()) com.locusable.admh.ui.components.ConversationBubble(message.fromUser) {
                                ConversationMessageText(message.text, message.fromUser,
                                    style = MaterialTheme.typography.bodyMedium,
                                    streaming = preview != null && message.key == "status:${current?.id}")
                            }
                            val outgoing = localMessages[message.key]
                            when (outgoing?.delivery) {
                                ChatDelivery.SAVING -> Text(appText(R.string.chat_saving),
                                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                ChatDelivery.FAILED -> {
                                    Text(appText(R.string.chat_send_failed),
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                                    TextButton(
                                        onClick = { voice.retryMessage(outgoing.id)?.let(::followTurn) },
                                        enabled = content.loaded && !sending && !cancelling && !voiceInputOpen && !running &&
                                            !canResume && approval == null && content.clarification == null,
                                        modifier = Modifier.testTag("chat-retry-send"),
                                    ) { Text(appText(R.string.retry_action)) }
                                }
                                else -> Unit
                            }
                            val options = content.clarification?.options.orEmpty()
                            if (current?.aiState == "needs_confirmation" && message.key == "status:${current.id}" &&
                                options.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    options.forEach { option ->
                                        SuggestionChip(onClick = { send(option) }, label = { Text(option) },
                                            enabled = !sending && !cancelling && !voiceInputOpen)
                                    }
                                }
                            }
                            if (timestamp != null) Text(timestamp.format(timeFormat),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (showScrollToBottom) {
                    FilledTonalIconButton(onClick = { scroll.requestScrollToItem(0) },
                        modifier = Modifier.align(if (showVoiceStatus) Alignment.BottomStart else Alignment.BottomCenter)
                            .padding(bottom = 4.dp).size(48.dp)) {
                        AppIcon(R.drawable.ic_expand, appText(R.string.chat_scroll_to_bottom))
                    }
                }
                if (showVoiceStatus) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(start = if (showScrollToBottom) 56.dp else 0.dp, bottom = 4.dp),
                    ) {
                        ChatVoiceInput(
                            finishRequested = voiceFinishRequested,
                            onDismiss = closeVoiceInput,
                            onResult = { transcript ->
                                val draft = if (input.isBlank()) transcript else input.trimEnd() + "\n" + transcript
                                if (draft.length <= 12_000) {
                                    input = draft
                                    inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
                                } else voiceError = appText(R.string.chat_voice_too_long)
                            },
                            onComplete = closeVoiceInput,
                            onError = { voiceError = it; voiceInputOpen = false },
                        )
                    }
                }
            }
            voiceError?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            if (sendFailed) Text(appText(R.string.chat_send_failed), color = MaterialTheme.colorScheme.error)
            taskActionError?.let { Text(appText(it), color = MaterialTheme.colorScheme.error) }
            if (!canResume && approval == null && content.clarification != null && current != null) {
                TextButton(onClick = { endTask(current) }, enabled = !sending && !cancelling,
                    modifier = Modifier.testTag("chat-end-task")) { Text(appText(R.string.chat_end_task)) }
            }
            if (canResume && current != null) {
                PausedChatActions(
                    taskId = current.id,
                    revision = current.revision,
                    enabled = !sending && !cancelling,
                    onResume = {
                        closeVoiceInput()
                        taskActionError = null
                        voice.resumeTask(current).also {
                            if (it == ResumeResult.RESUMED) followSentConversation = true
                        }
                    },
                    onEnd = { endTask(current) },
                )
            } else if (approval != null) {
                key(approval.id) {
                    OperationApprovalPanel(approval, enabled = !sending && !cancelling, maxListHeight = approvalListHeight) {
                        send(approve = it)
                    }
                }
            } else if (questionnaire != null) {
                key(questionnaire.id) {
                    ClarificationCard(
                        questionnaire,
                        enabled = !sending && !cancelling,
                        modifier = Modifier.heightIn(max = clarificationMaxHeight),
                    ) { send(replies = it) }
                }
            } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                com.locusable.admh.ui.components.AppTextField(
                    value = input,
                    onValueChange = {
                        if (!sending && it.length <= 12_000) {
                            if (it.isBlank()) inputQuestionId = null
                            else if (input.isBlank()) inputQuestionId = content.clarification?.id
                            input = it
                            inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("chat-input"),
                    placeholder = { Text(appText(R.string.memory_chat_placeholder)) },
                    maxLines = if (compactComposer) 1 else inputLines,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { send() }),
                )
                val actionEnabled = content.loaded && !sending && !cancelling
                val stopAction = running
                val colors = MaterialTheme.colorScheme
                Surface(
                    shape = CircleShape,
                    color = if (actionEnabled) colors.primary else colors.onSurface.copy(alpha = 0.12f),
                    contentColor = if (actionEnabled) colors.onPrimary else colors.onSurface.copy(alpha = 0.38f),
                    modifier = Modifier.size(52.dp).clip(CircleShape).testTag(if (stopAction) "chat-stop" else "chat-send")
                        .combinedClickable(
                            enabled = actionEnabled,
                            role = Role.Button,
                            interactionSource = sendInteractions,
                            indication = ripple(),
                            onLongClickLabel = if (running) null else appText(R.string.chat_voice_input),
                            onLongClick = if (running) null else ({
                                if (!voiceInputOpen) {
                                    voiceError = null
                                    voiceFinishRequested = false
                                    if (input.isBlank()) inputQuestionId = content.clarification?.id
                                    voiceInputOpen = true
                                }
                            }),
                            onClick = {
                                if (stopAction && current != null) endTask(current) else send()
                            },
                        ),
                ) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        AppIcon(if (stopAction) R.drawable.ic_stop else R.drawable.ic_send,
                            appText(if (stopAction) R.string.cancel_task else R.string.chat_send))
                    }
                }
            }
        }
    }
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PausedChatActions(taskId: String, revision: Int, enabled: Boolean,
    onResume: suspend () -> ResumeResult, onEnd: () -> Unit,
) {
    key(taskId, revision) {
        val scope = rememberCoroutineScope()
        var resuming by remember { mutableStateOf(false) }
        var resumeError by remember { mutableStateOf<Int?>(null) }
        resumeError?.let { Text(appText(it), color = MaterialTheme.colorScheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (enabled && !resuming) {
                        resuming = true
                        resumeError = null
                        scope.launch {
                            resumeError = try {
                                when (onResume()) {
                                    ResumeResult.RESUMED, ResumeResult.STALE -> null
                                    ResumeResult.MODEL_REQUIRED -> R.string.chat_resume_model_required
                                }
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { R.string.chat_resume_failed }
                            if (resumeError != null) resuming = false
                        }
                    }
                },
                enabled = enabled && !resuming,
                modifier = Modifier.testTag("chat-resume-task"),
            ) {
                Text(appText(if (resuming) R.string.chat_resuming_task else R.string.chat_resume_task))
            }
            TextButton(onClick = {
                if (enabled && !resuming) {
                    resumeError = null
                    onEnd()
                }
            }, enabled = enabled && !resuming,
                modifier = Modifier.testTag("chat-end-task")) { Text(appText(R.string.chat_end_task)) }
        }
    }
}

@Composable
private fun HomeNavigationButton(title: String, icon: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    FilledTonalButton(onClick = { focus.clearFocus(); onClick() }, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = com.locusable.admh.ui.components.AppShapes.control,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
        Icon(androidx.compose.ui.res.painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(title, style = MaterialTheme.typography.labelLarge,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}
