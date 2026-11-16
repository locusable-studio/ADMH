package com.locusable.cuip.ui.assistant

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.speech.ModelState
import com.locusable.cuip.ui.common.AppIcon
import com.locusable.cuip.ui.settings.SettingsAttentionDot
import com.locusable.cuip.ui.settings.rememberMicrophoneAllowed
import com.locusable.cuip.ui.settings.rememberSettingsAttention
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ConversationAssistant(voice: VoiceViewModel, onClose: () -> Unit, onShown: () -> Unit = {},
    onDismissing: () -> Unit = {}, presentationReady: Boolean = true, dismissRequested: Boolean = false,
    onStartRecording: () -> Unit = voice::start, autoListen: Boolean = true,
    onOpenSettings: (() -> Unit)? = null, autoStartRequest: Int? = null,
    onOpenNotes: (() -> Unit)? = null, onOpenNote: ((String) -> Unit)? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by voice.state.collectAsState()
    val busy by voice.busy.collectAsState()
    val model by voice.models.state.collectAsState()
    val draft by voice.draft.collectAsState()
    val level by voice.level.collectAsState()
    var content by remember { mutableStateOf(AssistantContentState()) }
    val conversation = content.conversation
    val microphoneAllowed by rememberMicrophoneAllowed()
    val attention = rememberSettingsAttention(microphoneAllowed, conversation?.aiState == "awaiting_model")
    val expansion = remember { mutableStateOf(false) }
    var freshConversation by remember { mutableStateOf(false) }
    var entranceComplete by rememberSaveable { mutableStateOf(false) }
    var laidOut by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val visibility = remember { Animatable(if (entranceComplete) 1f else 0f) }
    val latestOnShown by rememberUpdatedState(onShown)
    fun newConversation() {
        voice.startNewConversation()
        content = AssistantContentState(loaded = true, harness = true)
        expansion.value = false
        freshConversation = true
    }
    fun dismiss(after: () -> Unit = onClose) {
        if (closing) return
        voice.closeAssistant()
        onDismissing()
        closing = true
        scope.launch {
            visibility.animateTo(0f, tween(180))
            after()
        }
    }
    val openNote: ((String) -> Unit)? = onOpenNote?.let { open -> { id -> dismiss { open(id) } } }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) voice.closeAssistant() }
        lifecycle.addObserver(observer)
        onDispose { voice.closeAssistant(); lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(voice) {
        voice.assistantContent.collect { data ->
            if (!closing) {
                if (data.failed) android.widget.Toast.makeText(context, appText(R.string.read_failed), android.widget.Toast.LENGTH_SHORT).show()
                content = data
            }
        }
    }
    LaunchedEffect(closing, presentationReady, laidOut) {
        if (closing || !presentationReady || !laidOut) return@LaunchedEffect
        if (!entranceComplete) {
            withFrameNanos { }
            visibility.animateTo(1f, tween(240))
            entranceComplete = true
        }
        latestOnShown()
    }
    LaunchedEffect(conversation?.id, conversation?.revision) {
        val id = conversation?.id ?: return@LaunchedEffect
        val deadline = voice.confirmationDeadline(id) ?: return@LaunchedEffect
        kotlinx.coroutines.delay((deadline - System.currentTimeMillis()).coerceAtLeast(0))
        voice.expireConfirmations()
    }
    var startedRequest by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(autoStartRequest, entranceComplete, closing, model, content.loaded, busy, conversation?.aiState) {
        if (autoStartRequest != null && autoStartRequest != startedRequest && entranceComplete && !closing &&
            model == ModelState.Ready && content.loaded && !content.failed && !busy &&
            conversation?.aiState !in setOf("pending", "awaiting_model") &&
            (conversation?.aiState != "needs_confirmation" || !autoListen || !microphoneAllowed)) {
            startedRequest = autoStartRequest
            onStartRecording()
        }
    }
    LaunchedEffect(freshConversation, busy, model, microphoneAllowed, entranceComplete, closing) {
        if (freshConversation && !busy && entranceComplete && !closing && model == ModelState.Ready && microphoneAllowed) {
            freshConversation = false
            startedRequest = autoStartRequest
            onStartRecording()
        }
    }
    var followedUp by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(conversation?.id, conversation?.revision, busy, model, microphoneAllowed, autoListen, entranceComplete, closing) {
        if (autoListen && entranceComplete && !closing && !busy && microphoneAllowed && model == ModelState.Ready &&
            conversation?.aiState == "needs_confirmation" && followedUp != (conversation.id to conversation.revision)) {
            kotlinx.coroutines.delay(250)
            val current = voice.state.value
            if (current is VoiceState.Recording || current == VoiceState.Transcribing || current == VoiceState.Saving) return@LaunchedEffect
            followedUp = conversation.id to conversation.revision
            startedRequest = autoStartRequest
            onStartRecording()
        }
    }
    LaunchedEffect(dismissRequested) { if (dismissRequested) dismiss() }
    BackHandler { dismiss() }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val availableHeight = maxHeight
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = visibility.value }
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.42f)).then(blankAreaDismiss { dismiss() })
            .semantics { onClick(appText(R.string.close_capsules)) { dismiss(); true } })
        Surface(Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(16.dp)
            .widthIn(max = 720.dp).fillMaxWidth().heightIn(max = availableHeight * 0.85f)
            .onGloballyPositioned { laidOut = it.size.height > 0 }
            .graphicsLayer { translationX = size.width * (1f - visibility.value); alpha = visibility.value }
            .keepPanelOpen().testTag("assistant-session-card"),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 4.dp) {
            Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(appText(R.string.assistant_conversation), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    if (conversation != null && !busy) {
                        IconButton(colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.error), enabled = !closing && !cancelling, onClick = {
                            cancelling = true
                            scope.launch {
                                try { voice.cancelTask(conversation) }
                                catch (error: CancellationException) { throw error }
                                catch (_: Exception) { android.widget.Toast.makeText(context, appText(R.string.cancel_task_failed), android.widget.Toast.LENGTH_SHORT).show() }
                                finally { cancelling = false }
                            }
                        }) { AppIcon(R.drawable.ic_stop, appText(R.string.cancel_task)) }
                    }
                    if (onOpenNotes != null) IconButton(onClick = { dismiss(onOpenNotes) }, enabled = !closing) {
                        AppIcon(R.drawable.ic_note, appText(R.string.open_notes))
                    }
                    if (onOpenSettings != null) IconButton(onClick = { dismiss(onOpenSettings) }, enabled = !closing) {
                        BadgedBox(badge = { if (attention.needsAction) SettingsAttentionDot(MaterialTheme.colorScheme.primary) }) {
                            AppIcon(R.drawable.ic_settings, appText(R.string.settings))
                        }
                    }
                    IconButton(onClick = { dismiss() }, enabled = !closing) {
                        AppIcon(R.drawable.ic_close, appText(R.string.close_capsules))
                    }
                }
                val messages = content.completedMessages + content.conversationMessages
                val conversationHeight = availableHeight * 0.46f
                if (!content.loaded) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (content.failed) Text(appText(R.string.read_failed), Modifier.padding(12.dp))
                else if (conversation != null) {
                    IntakeConversationContent(conversation, clarificationQuestion(content.issue),
                        Modifier.weight(1f, fill = false), content.confirmationDetails, messages,
                        expandedHeight = conversationHeight, expansion = expansion,
                        onNewConversation = ::newConversation, onOpenNote = openNote)
                } else if (messages.isNotEmpty()) {
                    ConversationBubbles(messages, Modifier.weight(1f, fill = false), expandedHeight = conversationHeight,
                        expansion = expansion, onNewConversation = ::newConversation,
                        turnLimit = null, onOpenNote = openNote)
                } else Text(appText(R.string.assistant_conversation_hint), Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (model != ModelState.Ready) {
                    Column(Modifier.heightIn(max = availableHeight * 0.25f).verticalScroll(rememberScrollState()).padding(8.dp)) {
                        ModelDownloadCard(voice.models, compact = conversation != null)
                    }
                } else VoiceCaptureContent(state, draft, level, voice::stop,
                    { if (entranceComplete && !closing) onStartRecording() },
                    processing = conversation?.aiState == "pending", canStart = !closing && !cancelling && conversation?.aiState != "awaiting_model",
                    messageMaxHeight = minOf(124.dp, availableHeight * 0.2f),
                    conversationVisible = conversation != null || messages.isNotEmpty(),
                    interruptible = !busy && conversation?.harnessSessionId?.isNotBlank() == true)
            }
        }
    }
}
