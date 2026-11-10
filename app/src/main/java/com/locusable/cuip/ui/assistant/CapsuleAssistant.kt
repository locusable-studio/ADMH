package com.locusable.cuip.ui.assistant

import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.speech.*
import com.locusable.cuip.speech.ModelState
import com.locusable.cuip.ui.cards.ClassificationIndicator
import com.locusable.cuip.ui.cards.ItemSymbol
import com.locusable.cuip.ui.cards.RecordCardContent
import com.locusable.cuip.ui.cards.recordContainerColor
import com.locusable.cuip.ui.cards.recordForegroundColor
import com.locusable.cuip.ui.cards.reminderTimeLabel
import com.locusable.cuip.ui.settings.rememberMicrophoneAllowed
import com.locusable.cuip.ui.settings.rememberSettingsAttention
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CapsuleAssistant(voice: VoiceViewModel, onClose: () -> Unit, onShown: () -> Unit = {}, onDismissing: () -> Unit = {}, presentationReady: Boolean = true, dismissRequested: Boolean = false, onStartRecording: () -> Unit = voice::start, autoListen: Boolean = true,
    onOpenSettings: (() -> Unit)? = null, autoStartRequest: Int? = null) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by voice.state.collectAsState()
    val busy by voice.busy.collectAsState()
    val model by voice.models.state.collectAsState()
    val draft by voice.draft.collectAsState()
    val level by voice.level.collectAsState()
    var conversation by remember { mutableStateOf<CardRecord?>(null) }
    val microphoneAllowed by rememberMicrophoneAllowed()
    val settingsAttention = rememberSettingsAttention(microphoneAllowed, conversation?.aiState == "awaiting_model")
    var completedMessages by remember { mutableStateOf<List<ConversationMessage>>(emptyList()) }

    var conversationMessages by remember { mutableStateOf<List<ConversationMessage>>(emptyList()) }
    var question by remember { mutableStateOf("") }
    var confirmationDetails by remember { mutableStateOf("") }
    var freshConversationRequested by remember { mutableStateOf(false) }
    val conversationExpansion = remember { mutableStateOf(false) }
    fun newConversation() {
        voice.startNewConversation()
        completedMessages = emptyList()
        conversationMessages = emptyList()
        freshConversationRequested = true
        conversation = null
        question = ""
        confirmationDetails = ""
        conversationExpansion.value = false
    }
    LaunchedEffect(conversation?.id, conversation?.revision) {
        val id = conversation?.id ?: return@LaunchedEffect
        val deadline = voice.confirmationDeadline(id) ?: return@LaunchedEffect
        kotlinx.coroutines.delay((deadline - System.currentTimeMillis()).coerceAtLeast(0))
        voice.expireConfirmations()
    }
    val cached = remember(voice) { voice.cachedCards() }
    var records by remember { mutableStateOf(cached.orEmpty()) }
    var recordsLoaded by remember { mutableStateOf(cached != null) }
    var intakeLoaded by remember { mutableStateOf(false) }
    var entranceComplete by rememberSaveable { mutableStateOf(false) }

    val latestOnShown by rememberUpdatedState(onShown)
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var colorFilter by remember { mutableStateOf<CapsuleColorFilter?>(null) }
    var revealResultId by remember { mutableStateOf<String?>(null) }
    var typeFilter by remember { mutableStateOf<CapsuleTypeFilter?>(null) }
    val typeOptions = remember(records) { records.map(::capsuleTypeFilter).distinct().sortedBy { it.ordinal } }
    var showFilters by remember { mutableStateOf(false) }
    val colorOptions = remember(records) { records.map { capsuleColorFilter(it) }.distinct().sortedBy { it.index } }
    val visibleRecords = remember(records, colorFilter, typeFilter) { records.filter {
        (colorFilter == null || capsuleColorFilter(it) == colorFilter) &&
            (typeFilter == null || capsuleTypeFilter(it) == typeFilter)
    } }
    val allExpanded = remember(visibleRecords, expanded) { visibleRecords.isNotEmpty() && visibleRecords.all { it.id in expanded } }
    var laidOut by remember { mutableStateOf(false) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    var playbackPosition by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var playError by remember { mutableStateOf<String?>(null) }
    var operationError by remember { mutableStateOf<String?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(operationError) {
        operationError?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
            operationError = null
        }
    }
    var archiving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val visibility = remember { Animatable(if (entranceComplete) 1f else 0f) }
    var exitState by remember { mutableStateOf<VoiceState?>(null) }
    var exitDraft by remember { mutableStateOf("") }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(closing, presentationReady, laidOut) {
        if (closing || !presentationReady || !laidOut) return@LaunchedEffect
        if (!entranceComplete) {
            withFrameNanos { }
            visibility.animateTo(1f, tween(240, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            entranceComplete = true
        }
        latestOnShown()
    }
    fun dismiss(afterDismiss: () -> Unit = onClose) {
        if (closing) return
        exitState = state
        exitDraft = draft
        voice.closeAssistant()
        conversation = null
        confirmationDetails = ""
        question = ""
        onDismissing()
        closing = true
        voice.stop()
        player?.release()
        player = null
        playing = null
        scope.launch {
            visibility.animateTo(0f, tween(180, easing = androidx.compose.animation.core.FastOutLinearInEasing))
            afterDismiss()
        }
    }
    fun stopPlayback() { player?.release(); player = null; playing = null; loading = false; playbackPosition = 0 }
    fun play(record: CardRecord) {
        if (playing == record.id) { stopPlayback(); return }
        stopPlayback()
        playError = null
        val next = MediaPlayer()
        player = next
        playing = record.id
        loading = true
        try {
            next.setDataSource(record.audio.absolutePath)
            next.setOnPreparedListener { if (player === it) { loading = false; it.start() } }
            next.setOnCompletionListener { if (player === it) stopPlayback() }
            next.setOnErrorListener { media, _, _ ->
                if (player === media) { stopPlayback(); playError = record.id }
                true
            }
            next.prepareAsync()
        } catch (_: Exception) { stopPlayback(); playError = record.id }
    }
    fun archiveRecord(record: CardRecord) {
        if (archiving) return
        archiving = true
        if (playing == record.id) stopPlayback()
        scope.launch {
            try {
                voice.archiveRecord(record.id)
                expanded = expanded - record.id
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { operationError = appText(R.string.archive_failed_period) }
            finally { archiving = false }
        }
    }
    LaunchedEffect(player, loading) {

        val current = player ?: return@LaunchedEffect
        if (loading) return@LaunchedEffect
        while (player === current) {
            playbackPosition = runCatching { current.currentPosition }.getOrDefault(0)
            kotlinx.coroutines.delay(100)
        }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) { voice.closeAssistant(); stopPlayback() } }
        lifecycle.addObserver(observer)
        onDispose { voice.closeAssistant(); lifecycle.removeObserver(observer); stopPlayback() }
    }
    LaunchedEffect(voice) {
        voice.capsuleRecords.collect { data ->
            if (closing) return@collect
            if (data.failed) {
                operationError = appText(R.string.read_failed)
            } else {
                val finished = conversation?.id?.takeIf { it != data.conversation?.id }
                val result = data.cards.firstOrNull { it.sourceId == finished }
                if (result != null && colorFilter != null && capsuleColorFilter(result) != colorFilter) {
                    colorFilter = null
                }
                if (result != null && typeFilter != null && capsuleTypeFilter(result) != typeFilter) typeFilter = null
                if (result != null) {
                    revealResultId = result.id
                }
                records = data.cards
                confirmationDetails = data.confirmationDetails
                completedMessages = data.completedMessages
                conversationMessages = data.conversationMessages
                conversation = data.conversation
                question = if (data.conversation == null) "" else clarificationQuestion(data.issue)
            }
            recordsLoaded = data.loaded
            intakeLoaded = data.loaded && !data.failed
        }
    }
    LaunchedEffect(state is VoiceState.Recording) { if (state is VoiceState.Recording) stopPlayback() }
    var startedRequest by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(autoStartRequest, entranceComplete, closing, model, intakeLoaded, busy, conversation?.aiState) {
        if (autoStartRequest != null && autoStartRequest != startedRequest && entranceComplete &&
            !closing && model == ModelState.Ready && intakeLoaded && !busy) {
            if (conversation?.aiState !in setOf("pending", "awaiting_model") &&
                (conversation?.aiState != "needs_confirmation" || !autoListen || !microphoneAllowed)) {
                startedRequest = autoStartRequest
                onStartRecording()
            }
        }
    }
    LaunchedEffect(freshConversationRequested, busy, model, microphoneAllowed, entranceComplete, closing) {
        if (freshConversationRequested && !busy && entranceComplete && !closing &&
            model == ModelState.Ready && microphoneAllowed) {
            freshConversationRequested = false
            startedRequest = autoStartRequest
            stopPlayback()
            onStartRecording()
        }
    }
    var followedUp by remember { mutableStateOf<Pair<String, Int>?>(null) }
    LaunchedEffect(conversation?.id, conversation?.revision, entranceComplete, closing, model, autoListen, microphoneAllowed, busy) {
        if (autoListen && microphoneAllowed && entranceComplete && !closing && model == ModelState.Ready &&
            !busy && conversation?.aiState == "needs_confirmation" &&
            followedUp != (conversation!!.id to conversation!!.revision)) {
            kotlinx.coroutines.delay(250)
            val current = voice.state.value
            if (current is VoiceState.Recording || current == VoiceState.Transcribing || current == VoiceState.Saving) {
                return@LaunchedEffect
            }
            followedUp = conversation!!.id to conversation!!.revision
            startedRequest = autoStartRequest
            stopPlayback()
            onStartRecording()
        }
    }
    var previousIds by remember { mutableStateOf(records.map { it.id }.toSet()) }
    LaunchedEffect(records, colorFilter, typeFilter, revealResultId, entranceComplete) {
        expanded = expanded.intersect(records.map { it.id }.toSet())
        val head = visibleRecords.firstOrNull()?.id
        if (entranceComplete) {
            val resultIndex = visibleRecords.indexOfFirst { it.id == revealResultId }
            if (resultIndex >= 0) {
                listState.animateScrollToItem(resultIndex)
                revealResultId = null
            } else if (head != null && head !in previousIds) {
                listState.animateScrollToItem(0)
            }
        }
        previousIds = records.map { it.id }.toSet()
    }
    LaunchedEffect(dismissRequested) { if (dismissRequested) dismiss() }
    BackHandler { dismiss() }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val compact = maxHeight < 420.dp
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = visibility.value }
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.42f)).then(blankAreaDismiss { dismiss() })
            .semantics { onClick(appText(R.string.close_capsules)) { dismiss(); true } })
        Column(Modifier.align(Alignment.BottomEnd).fillMaxHeight()
            .onGloballyPositioned { laidOut = it.size.height > 0 }
            .graphicsLayer { translationX = size.width * (1f - visibility.value) }
            .then(blankAreaDismiss { dismiss() })
            .safeDrawingPadding().padding(start = 16.dp, end = 16.dp,
                top = if (compact) 8.dp else 24.dp, bottom = if (compact) 8.dp else 12.dp)
            .widthIn(max = 840.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (records.isNotEmpty() || onOpenSettings != null) {
                CapsuleToolbar(colorOptions, colorFilter, showFilters, allExpanded,
                    enabled = recordsLoaded && entranceComplete && !closing && !archiving,
                    types = typeOptions, selectedType = typeFilter,
                    onTypeFilter = { selected ->
                        stopPlayback()
                        typeFilter = selected
                        scope.launch { listState.scrollToItem(0) }
                    },
                    onToggleFilters = { showFilters = !showFilters },
                    onFilter = { selected ->
                        stopPlayback()
                        colorFilter = selected
                        scope.launch { listState.scrollToItem(0) }
                    },
                    onToggleExpanded = {
                        expanded = if (allExpanded) expanded - visibleRecords.map { it.id }.toSet()
                            else expanded + visibleRecords.map { it.id }
                    },
                    settingsEnabled = entranceComplete && !closing && !archiving,
                    settingsNeedsAction = settingsAttention.needsAction,
                    onOpenSettings = onOpenSettings?.let { open -> { dismiss(open) } })
            }
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val availableHeight = maxHeight
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        if (!recordsLoaded) Surface(Modifier.align(Alignment.BottomEnd), shape = RoundedCornerShape(24.dp)) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                Text(appText(R.string.loading_records), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (visibleRecords.isEmpty() && (colorFilter != null || typeFilter != null)) {
                            Surface(Modifier.align(Alignment.BottomEnd), shape = RoundedCornerShape(24.dp)) {
                                TextButton(onClick = { colorFilter = null; typeFilter = null }) { Text(appText(R.string.no_filtered_records)) }
                            }
                        }
                        LazyColumn(Modifier.fillMaxSize(), state = listState, reverseLayout = true, horizontalAlignment = Alignment.End,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
                            items(visibleRecords, key = { it.id }) { record ->
                                val contentStart = remember(record.id) { BringIntoViewRequester() }
                                val open = record.id in expanded
                                val container = recordContainerColor(record.category, record.colorIndex)
                                Surface(shape = RoundedCornerShape(24.dp), color = container,
                                    contentColor = recordForegroundColor(record.category, record.colorIndex), shadowElevation = 2.dp,
                                    border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                    modifier = Modifier.wrapContentWidth(Alignment.End).bringIntoViewRequester(contentStart)
                                        .animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = tween(120))
                                        .clip(RoundedCornerShape(24.dp))
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClickLabel = if (open) appText(R.string.collapse_content) else appText(R.string.expand_content),
                                            enabled = entranceComplete && !closing,
                                            onClick = {
                                                if (open) expanded = expanded - record.id else {
                                                    expanded = expanded + record.id
                                                    scope.launch {
                                                        kotlinx.coroutines.delay(260)
                                                        if (!closing && record.id in expanded) {
                                                            contentStart.bringIntoView(Rect(0f, 0f, 1f, 1f))
                                                        }
                                                    }
                                                }
                                            })) {
                                    CapsuleContentTransition(open,
                                        summary = { CapsuleSummary(record) },
                                        content = {
                                            RecordCardContent(record, playing, playbackPosition, loading, ::play, ::archiveRecord,
                                                playbackEnabled = !closing && state !is VoiceState.Recording && state != VoiceState.Transcribing && state != VoiceState.Saving,
                                                archiveEnabled = !archiving && !closing,
                                                playbackError = playError == record.id, showColors = true, onSetColor = voice::setRecordColor)
                                        })
                                }
                            }
                        }
                    }
                    val message = completedMessages.lastOrNull()?.text
                    Surface(Modifier.fillMaxWidth().heightIn(max = availableHeight * 0.65f).keepPanelOpen(),
                        shape = RoundedCornerShape(24.dp), color = if (conversation == null && message == null && model == ModelState.Ready) androidx.compose.ui.graphics.Color.Transparent else MaterialTheme.colorScheme.surfaceContainerHigh) {
                        Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (conversation != null) {
                                IntakeConversationContent(conversation!!, question, Modifier.weight(1f, fill = false), confirmationDetails,
                                    completedMessages + conversationMessages, expandedHeight = availableHeight * 0.5f,
                                    expansion = conversationExpansion, onNewConversation = ::newConversation)
                            } else if (message != null) {
                                ConversationBubbles(completedMessages,
                                    Modifier.weight(1f, fill = false), expandedHeight = availableHeight * 0.5f,
                                    expansion = conversationExpansion, onNewConversation = ::newConversation)
                            }
                            if (model != ModelState.Ready) {
                                Column(Modifier.heightIn(max = if (conversation == null) minOf(240.dp, availableHeight * 0.35f) else 64.dp)
                                    .verticalScroll(rememberScrollState()).padding(8.dp)) { ModelDownloadCard(voice.models, compact = conversation != null) }
                            } else {
                                VoiceCaptureContent(exitState ?: state, if (closing) exitDraft else draft, level, voice::stop,
                                    { if (entranceComplete && !closing) { stopPlayback(); onStartRecording() } },
                                    processing = conversation?.aiState == "pending", canStart = conversation?.aiState != "awaiting_model",
                                    messageMaxHeight = minOf(124.dp, availableHeight * 0.20f),
                                    conversationVisible = conversation != null || message != null)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CapsuleSummary(record: CardRecord) {
    Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (record.aiState == "pending" && !record.archived) ClassificationIndicator()
        else when (record.category) {
            "item" -> ItemSymbol(record.items.firstOrNull { !it.archived }?.symbol ?: "inventory_2", size = 20.dp, tint = LocalContentColor.current)
            "todo" -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_reminder), null, Modifier.size(20.dp))
            "measurement" -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_measurement), null, Modifier.size(20.dp))
            "ledger" -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_ledger), null, Modifier.size(20.dp))
            else -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_note), null, Modifier.size(20.dp))
        }
        val summary = when (record.category) {
            "measurement" -> record.measurementEntry?.let { "${it.metric} · ${it.quantity}" } ?: record.text
            "ledger" -> record.ledgerEntry?.let { "${it.typeLabel} ${it.amountLabel}" } ?: record.text
            "item" -> record.items.filterNot { it.archived }.joinToString("、") { "${it.name} · ${it.location}" }.ifBlank { record.text }
            "todo" -> record.reminderTitle.ifBlank { record.text }
            else -> record.text
        }
        Column(Modifier.weight(1f, fill = false)) {
            Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 18.sp))
            if (record.category == "todo" && record.reminderAt != null) {
                Text(reminderTimeLabel(record.reminderAt), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp),
                    color = recordForegroundColor(record.category, record.colorIndex).copy(alpha = 0.8f))
            }
        }
    }
}

@Composable
internal fun CapsuleContentTransition(
    expanded: Boolean,
    summary: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    AnimatedContent(targetState = expanded, contentAlignment = Alignment.BottomEnd,
        transitionSpec = {
            (fadeIn(tween(120, delayMillis = 90)) togetherWith fadeOut(tween(90)))
                .using(SizeTransform(clip = true) { _, _ -> tween(240, easing = FastOutSlowInEasing) })
        }, label = "capsuleExpansion") { open ->
        if (open) {
            Column(Modifier.fillMaxWidth()) { content() }
        } else {
            Box(Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp)) { summary() }
        }
    }
}
