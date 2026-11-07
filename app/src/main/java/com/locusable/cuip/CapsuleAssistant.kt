package com.locusable.cuip

import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.cuip.speech.*
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException

@Composable
internal fun CapsuleAssistant(voice: VoiceViewModel, onClose: () -> Unit, onSettings: () -> Unit, onShown: () -> Unit = {}, onDismissing: () -> Unit = {}, presentationReady: Boolean = true) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by voice.state.collectAsState()
    val model by voice.models.state.collectAsState()
    val draft by voice.draft.collectAsState()
    val level by voice.level.collectAsState()
    var records by remember { mutableStateOf(RecordingStore.cachedList(context)?.filterNot { it.archived }.orEmpty()) }
    var recordsLoaded by remember { mutableStateOf(RecordingStore.cachedList(context) != null) }
    var entranceComplete by rememberSaveable { mutableStateOf(false) }

    val latestOnShown by rememberUpdatedState(onShown)
    var expanded by remember { mutableStateOf<String?>(null) }
    var positioning by remember { mutableStateOf(false) }
    var laidOut by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    var location by remember { mutableStateOf<String?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf<String?>(null) }
    var playbackPosition by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var playError by remember { mutableStateOf<String?>(null) }
    var operationError by remember { mutableStateOf<String?>(null) }
    var archiving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val visibility = remember { Animatable(if (entranceComplete) 1f else 0f) }
    var exitState by remember { mutableStateOf<VoiceState?>(null) }
    var exitDraft by remember { mutableStateOf("") }
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(recordsLoaded, closing, presentationReady, laidOut) {
        if (closing || !recordsLoaded || !presentationReady || !laidOut) return@LaunchedEffect
        if (!entranceComplete) {
            withFrameNanos { }
            visibility.animateTo(1f, tween(240, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            entranceComplete = true
        }
        latestOnShown()
    }
    fun dismiss() {
        if (closing) return
        exitState = state
        exitDraft = draft
        onDismissing()
        closing = true
        voice.cancelRecording()
        player?.release()
        player = null
        playing = null
        scope.launch {
            visibility.animateTo(0f, tween(180, easing = androidx.compose.animation.core.FastOutLinearInEasing))
            onClose()
        }
    }
    fun stopPlayback() { player?.release(); player = null; playing = null; loading = false; playbackPosition = 0 }
    fun play(record: SavedRecording) {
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
    fun archiveRecord(record: SavedRecording) {
        if (archiving) return
        archiving = true
        if (playing == record.id) stopPlayback()
        scope.launch {
            try {
                RecordingStore.archive(context, record.id)
                if (expanded == record.id) expanded = null
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { operationError = "归档失败，请重试。" }
            finally { archiving = false }
        }
    }
    fun archiveLocationItem(item: ItemLocation) {
        if (archiving) return
        archiving = true
        scope.launch {
            try {
                val matching = records.filter { record -> record.items.any { !it.archived && it.name == item.name && it.location == item.location } }
                if (matching.any { it.id == playing }) stopPlayback()
                matching.forEach { record -> RecordingStore.archive(context, record.id, item.name, item.location) }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { operationError = "归档未完成，请重试。" }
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
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stopPlayback() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stopPlayback() }
    }
    LaunchedEffect(Unit) {
        RecordingStore.changes.collect {
            try {
                records = RecordingStore.list(context).filterNot { it.archived }
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { operationError = "无法读取记录，请重新打开胶囊。" }
            recordsLoaded = true
        }
    }
    LaunchedEffect(state is VoiceState.Recording) { if (state is VoiceState.Recording) stopPlayback() }
    var previousIds by remember { mutableStateOf(records.map { it.id }.toSet()) }
    LaunchedEffect(records) {
        val head = records.firstOrNull()?.id
        if (entranceComplete && head != null && head !in previousIds) listState.animateScrollToItem(0)
        previousIds = records.map { it.id }.toSet()
    }
    BackHandler { dismiss() }
    Box(Modifier.fillMaxSize().clipToBounds()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = visibility.value }
            .background(Color.Black.copy(alpha = 0.20f)).clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
            onClickLabel = "关闭胶囊", onClick = ::dismiss))
        Column(Modifier.align(Alignment.BottomEnd).fillMaxHeight()
            .onGloballyPositioned { laidOut = it.size.height > 0 }
            .graphicsLayer { translationX = size.width * (1f - visibility.value) }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = ::dismiss)
            .safeDrawingPadding().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)
            .widthIn(max = 840.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val cardMaxHeight = maxHeight
                LazyColumn(Modifier.fillMaxSize(), state = listState, reverseLayout = true, horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
                    items(records, key = { it.id }) { record ->
                        var bottomOffset by remember(record.id) { mutableIntStateOf(0) }
                        val open = expanded == record.id
                        val container = recordContainerColor(record.category, record.colorIndex)
                        val availableHeight = (cardMaxHeight - with(density) { bottomOffset.toDp() }).coerceAtLeast(48.dp)
                        Surface(shape = RoundedCornerShape(24.dp), color = container,
                            contentColor = recordForegroundColor(record.category, record.colorIndex), shadowElevation = 2.dp,
                            border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier.wrapContentWidth(Alignment.End)
                                .animateItem(fadeInSpec = null, placementSpec = null, fadeOutSpec = tween(120))
                                .clip(RoundedCornerShape(24.dp))
                                .clickable(
                                    onClickLabel = if (open) "收起内容" else "展开内容",
                                    enabled = entranceComplete && !closing && !positioning,
                                    onClick = {
                                        if (open) expanded = null else {
                                            positioning = true
                                            scope.launch {
                                                try {
                                                    val index = records.indexOfFirst { it.id == record.id }
                                                    if (index < 0) return@launch
                                                    fun available(): Int {
                                                        val layout = listState.layoutInfo
                                                        val offset = layout.visibleItemsInfo.firstOrNull { it.key == record.id }?.offset ?: 0
                                                        return (layout.viewportSize.height - offset.coerceAtLeast(0)).coerceAtLeast(1)
                                                    }
                                                    val minimum = minOf(with(density) { 320.dp.roundToPx() }, listState.layoutInfo.viewportSize.height)
                                                    if (available() < minimum) listState.animateScrollToItem(index)
                                                    if (!closing) {
                                                        bottomOffset = (listState.layoutInfo.viewportSize.height - available()).coerceAtLeast(0)
                                                        expanded = record.id
                                                    }
                                                } finally { positioning = false }
                                            }
                                        }
                                    })) {
                            CapsuleContentTransition(open, availableHeight,
                                summary = { CapsuleSummary(record) },
                                content = {
                                    RecordCardContent(record, playing, playbackPosition, loading, ::play, ::archiveRecord,
                                        onLocationClick = { location = it },
                                        playbackEnabled = !closing && state !is VoiceState.Recording && state != VoiceState.Transcribing && state != VoiceState.Saving,
                                        archiveEnabled = !archiving && !closing,
                                        playbackError = playError == record.id, showColors = true)
                                })
                        }
                    }
                }
            }
            if (model != ModelState.Ready) {
                Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(16.dp).heightIn(max = 240.dp).verticalScroll(rememberScrollState())) { ModelDownloadCard(voice.models) }
                }
            } else {
                VoiceCaptureContent(exitState ?: state, if (closing) exitDraft else draft, level, voice::stop, { if (entranceComplete && !closing) { stopPlayback(); voice.start() } }, onSettings)
            }
        }
    }
    location?.let { name -> AlertDialog(onDismissRequest = { location = null }, title = { Text(name) },
        text = { LazyColumn { items(records.flatMap { it.items }.filter { !it.archived && it.location == name }.distinctBy { it.name to it.location }) { item ->
            Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ItemSymbol(item.symbol, size = 28.dp, tint = MaterialTheme.colorScheme.tertiary)
                Text(item.name, Modifier.weight(1f))
                IconButton(enabled = !archiving, onClick = { archiveLocationItem(item) }) { AppIcon(R.drawable.ic_archive, "归档${item.name}") }
            }
        } } }, confirmButton = { TextButton(onClick = { location = null }) { Text("关闭") } }) }
    operationError?.let { message ->
        AlertDialog(onDismissRequest = { operationError = null },
            title = { Text("操作未完成") }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { operationError = null }) { Text("确定") } })
    }
}

@Composable
internal fun CapsuleSummary(record: SavedRecording) {
    Row(Modifier.heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (record.category) {
            "item" -> ItemSymbol(record.items.firstOrNull { !it.archived }?.symbol ?: "inventory_2", size = 20.dp, tint = LocalContentColor.current)
            "todo" -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_reminder), null, Modifier.size(20.dp))
            else -> Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_note), null, Modifier.size(20.dp))
        }
        val summary = when (record.category) {
            "item" -> record.items.filterNot { it.archived }.joinToString("、") { "${it.name} · ${it.location}" }.ifBlank { record.text }
            "todo" -> record.reminderText.ifBlank { record.text }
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
    maxHeight: androidx.compose.ui.unit.Dp,
    summary: @Composable () -> Unit,
    content: @Composable () -> Unit
) {
    AnimatedContent(targetState = expanded, contentAlignment = Alignment.BottomEnd,
        transitionSpec = {
            (fadeIn(tween(120, delayMillis = 90)) togetherWith fadeOut(tween(90)))
                .using(SizeTransform(clip = true) { _, _ -> tween(240, easing = FastOutSlowInEasing) })
        }, label = "capsuleExpansion") { open ->
        if (open) {
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).verticalScroll(rememberScrollState())) { content() }
        } else {
            Box(Modifier.widthIn(max = 280.dp).padding(horizontal = 12.dp, vertical = 8.dp)) { summary() }
        }
    }
}
