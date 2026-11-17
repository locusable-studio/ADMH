package com.locusable.admh.ui.assistant

import com.locusable.admh.domain.conversation.ConversationMessage
import com.locusable.admh.domain.conversation.AssistantContentState

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsGroup
import com.locusable.admh.ui.settings.SettingsRow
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
    val capture by AmbientRecorder.state.collectAsState()
    val typing = WindowInsets.isImeVisible
    val context = androidx.compose.ui.platform.LocalContext.current
    val speechState by voice.models.state.collectAsState()
    val enrolling by com.locusable.admh.speaker.SpeakerEnrollment.active.collectAsState()
    var capturePermissionsAllowed by remember { mutableStateOf(com.locusable.admh.capture.hasMemoryCapturePermissions(context)) }
    var captureAllowed by remember { mutableStateOf(com.locusable.admh.capture.canToggleMemoryCapture(context)) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, speechState, enrolling, capture.recording) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                captureAllowed = com.locusable.admh.capture.canToggleMemoryCapture(context)
                capturePermissionsAllowed = com.locusable.admh.capture.hasMemoryCapturePermissions(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        captureAllowed = com.locusable.admh.capture.canToggleMemoryCapture(context)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var input by rememberSaveable { mutableStateOf("") }
    var inputId by rememberSaveable { mutableStateOf("${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}") }
    var voiceInputOpen by remember { mutableStateOf(false) }
    var voiceFinishRequested by remember { mutableStateOf(false) }
    val sendInteractions = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    LaunchedEffect(sendInteractions) {
        sendInteractions.interactions.collect { interaction ->
            if (voiceInputOpen && !voiceFinishRequested) when (interaction) {
                is androidx.compose.foundation.interaction.PressInteraction.Release -> voiceFinishRequested = true
                is androidx.compose.foundation.interaction.PressInteraction.Cancel -> voiceInputOpen = false
            }
        }
    }
    var sending by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val current = content.conversation
    val running = current?.aiState == "pending"
    val messages = content.completedMessages + content.conversationMessages + if (current != null) listOf(ConversationMessage(
        when (current.aiState) {
            "pending" -> current.aiError.ifBlank { appText(R.string.conversation_processing) }
            "needs_confirmation" -> clarificationQuestion(content.issue)
            "awaiting_model" -> appText(R.string.conversation_model_required)
            else -> current.aiError
        }, false, key = "status:${current.id}")) else emptyList()
    val scroll = remember { androidx.compose.foundation.lazy.LazyListState() }
    val showScrollToBottom by remember { derivedStateOf { scroll.canScrollBackward } }
    val messageKeys = messages.mapIndexed { index, message -> message.key.ifBlank { "legacy:$index" } }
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
    val prerequisitesMissing = speechState != com.locusable.admh.speech.ModelState.Ready || !capturePermissionsAllowed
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
            catch (_: Exception) { error = appText(R.string.read_failed) }
        }
    }
    fun send() {
        if (!content.loaded || sending || running || cancelling || voiceInputOpen || input.isBlank()) return
        val text = input.trim()
        sending = true
        error = ""
        scope.launch {
            try {
                if (voice.sendText(text, inputId)) { followSentConversation = true; input = ""; inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}" }
                else error = appText(R.string.chat_send_failed)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error = appText(R.string.chat_send_failed) }
            finally { sending = false }
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 720.dp).fillMaxSize().padding(padding)) {
    val inputLines = if (maxHeight < 360.dp) 2 else 4
    val stackNavigation = maxWidth < (280 * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp
    Column(Modifier.fillMaxSize().testTag("agent-home"), verticalArrangement = Arrangement.spacedBy(8.dp)) {

        SettingsPageTitle(appText(R.string.app_name), actions = {
            FilledTonalIconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_settings),
                    appText(R.string.settings), Modifier.size(20.dp))
            }
        })
        if (prerequisitesMissing) { SettingsGroup {
            if (speechState != com.locusable.admh.speech.ModelState.Ready)
                SettingsRow(appText(R.string.speech_model), appText(R.string.capture_model_required), R.drawable.ic_mic) {
                    onOpenPrerequisite("语音模型")
                }
            if (!capturePermissionsAllowed) SettingsRow(appText(R.string.permissions), appText(R.string.capture_permissions_hint), R.drawable.ic_nav_permission,
                enabled = true) { onOpenPrerequisite("权限") }
        }
        }
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (stackNavigation) 1 else 2,
            itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HomeNavigationButton(appText(R.string.all_day_memory), R.drawable.ic_mic, onOpenMemories, Modifier.weight(1f))
                HomeNavigationButton(appText(R.string.note_cards), R.drawable.ic_note, onOpenNotes, Modifier.weight(1f))
            }
            Row(if (stackNavigation) Modifier.fillMaxWidth() else Modifier,
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
                Text(appText(R.string.memory_capture_label), modifier = Modifier.widthIn(max = 80.dp),
                    style = MaterialTheme.typography.labelMedium, maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Switch(capture.recording, onCheckedChange = onCapture, enabled = captureAllowed && !capture.stopping,
                    modifier = Modifier.semantics { contentDescription = appText(R.string.memory_capture_label) })
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(state = scroll, reverseLayout = true, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (messages.isEmpty()) item(key = "empty") {
            com.locusable.admh.ui.components.AppEmptyState(appText(R.string.memory_chat_title))
        } else {
            itemsIndexed(messages.asReversed(), key = { index, _ -> messageKeys[messageKeys.lastIndex - index] }) { _, message ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = if (message.fromUser) Arrangement.End else Arrangement.Start) {
                    Surface(Modifier.fillMaxWidth(0.92f), shape = com.locusable.admh.ui.components.AppShapes.container,
                        color = if (message.fromUser) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(12.dp)) {
                            ConversationMessageText(message.text, message.fromUser, style = MaterialTheme.typography.bodyMedium)
                            if (message.at > 0) Text(
                                java.time.Instant.ofEpochMilli(message.at).atZone(java.time.ZoneId.systemDefault())
                                    .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm", com.locusable.admh.AppLanguage.locale())),
                                modifier = Modifier.align(Alignment.End).padding(top = 4.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)

                        }
                    }
                }
            }
        }
        }
            if (voiceInputOpen) Box(Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 8.dp, end = 60.dp)) {
                ChatVoiceInput(
                finishRequested = voiceFinishRequested,
                onDismiss = { voiceInputOpen = false },
                onResult = { transcript ->
                    val draft = if (input.isBlank()) transcript else input.trimEnd() + "\n" + transcript
                    if (draft.length <= 12_000) {
                        input = draft
                        inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
                        error = ""
                    } else { error = appText(R.string.chat_voice_too_long); voiceInputOpen = false }
                },
                onComplete = { voiceInputOpen = false },
                onError = { error = it; voiceInputOpen = false },
            )
            }
            if (showScrollToBottom) {
                FilledTonalIconButton(onClick = { scroll.requestScrollToItem(0) },
                    modifier = Modifier.align(if (voiceInputOpen) Alignment.BottomEnd else Alignment.BottomCenter).padding(bottom = 4.dp).size(48.dp),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    AppIcon(R.drawable.ic_expand, appText(R.string.chat_scroll_to_bottom))
                }
            }
        }
        if (error.isNotBlank() || content.failed) Text(error.ifBlank { appText(R.string.read_failed) }, color = MaterialTheme.colorScheme.error)
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.locusable.admh.ui.components.AppTextField(input, { if (!sending && it.length <= 12_000) { input = it; inputId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}" } }, Modifier.weight(1f).testTag("chat-input"),
                placeholder = { Text(appText(R.string.memory_chat_placeholder)) }, maxLines = inputLines,
                keyboardOptions = KeyboardOptions(imeAction = if (running) ImeAction.Default else ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }))
            val actionEnabled = content.loaded && !sending && !cancelling
            Surface(shape = CircleShape,
                color = if (actionEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                contentColor = if (actionEnabled) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                modifier = Modifier.size(52.dp).testTag(if (running) "chat-stop" else "chat-send")
                    .combinedClickable(enabled = actionEnabled, role = Role.Button, interactionSource = sendInteractions, indication = androidx.compose.material3.ripple(),
                        onLongClickLabel = if (running) null else appText(R.string.chat_voice_input),
                        onLongClick = if (running) null else ({ if (!voiceInputOpen) { error = ""; voiceFinishRequested = false; voiceInputOpen = true } }),
                        onClick = {

                if (voiceInputOpen) Unit else if (running && current != null) {
                    if (!cancelling) {
                        cancelling = true
                        error = ""
                        scope.launch {
                            try { voice.cancelTask(current) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { error = appText(R.string.cancel_task_failed) }
                            finally { cancelling = false }
                        }
                    }
                } else send()
            })) { Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                AppIcon(if (running) R.drawable.ic_stop else R.drawable.ic_send,
                    appText(if (running) R.string.cancel_task else R.string.chat_send))
            } }
        }
    }
}

}

@Composable
private fun HomeNavigationButton(title: String, icon: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val showIcon = maxWidth >= (104 * androidx.compose.ui.platform.LocalDensity.current.fontScale).dp
        FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            shape = CircleShape,
            colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
            if (showIcon) {
                Icon(androidx.compose.ui.res.painterResource(icon), contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(title, style = MaterialTheme.typography.labelLarge,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
