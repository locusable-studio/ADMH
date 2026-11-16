package com.locusable.cuip.ui.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.localizedMessage
import com.locusable.cuip.speech.*
import com.locusable.cuip.speech.ModelState
import com.locusable.cuip.speech.SpeechModelStore
import com.locusable.cuip.ui.common.AppIcon
import kotlin.math.sqrt
import kotlinx.coroutines.delay

@Composable
internal fun VoiceCaptureContent(
    state: VoiceState, draft: String, level: Float,
    onStop: () -> Unit, onStart: () -> Unit,
    processing: Boolean = false, canStart: Boolean = true,
    messageMaxHeight: Dp = 124.dp,
    conversationVisible: Boolean = false, interruptible: Boolean = false
) {
    val recording = state is VoiceState.Recording
    val active = processing || recording || state == VoiceState.Transcribing || state == VoiceState.Saving
    val compactProgress = processing && conversationVisible && !recording
    var entered by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val expandedWidth = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * 0.5f).dp
    val width by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (active && entered && !compactProgress) expandedWidth.coerceAtLeast(
            if (recording && !conversationVisible) 144.dp else 240.dp
        ) else 48.dp,
        animationSpec = androidx.compose.animation.core.tween(260), label = "recordingCapsuleWidth")
    val transcriptScroll = rememberScrollState()
    LaunchedEffect(draft, transcriptScroll.maxValue) {
        transcriptScroll.animateScrollTo(transcriptScroll.maxValue)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (active && !compactProgress && !conversationVisible && draft.isNotBlank()) {
            Surface(modifier = Modifier.keepPanelOpen(), shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(draft, Modifier.heightIn(max = messageMaxHeight).verticalScroll(transcriptScroll).padding(12.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
        val message = when (state) {
            is VoiceState.Failed -> state.message
            is VoiceState.Empty -> state.message
            else -> null
        }
        if (!processing && !conversationVisible && message != null) {
            Surface(modifier = Modifier.keepPanelOpen(), shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    Text(localizedMessage(message), Modifier.heightIn(max = messageMaxHeight.coerceAtLeast(36.dp))
                        .verticalScroll(rememberScrollState()).padding(vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Surface(Modifier.width(width).height(48.dp).clickable(
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null, onClick = {})
            .semantics { contentDescription = appText(R.string.recording_capsule) },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            shadowElevation = 2.dp) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (compactProgress) Arrangement.Center else Arrangement.End) {
                if (compactProgress) {
                    if (interruptible) IconButton(enabled = canStart, onClick = onStart, modifier = Modifier.size(48.dp)) {
                        AppIcon(R.drawable.ic_mic, appText(R.string.start_recording))
                    } else CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    if (active) {
                        Row(Modifier.weight(1f).clipToBounds().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (state is VoiceState.Recording) {
                                CircularProgressIndicator(progress = { state.remainingFraction }, modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp, trackColor = androidx.compose.ui.graphics.Color.Transparent, gapSize = 0.dp)
                                Spacer(Modifier.width(10.dp))
                                if (conversationVisible) {
                                    Text(appText(R.string.conversation_listening), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                                    Spacer(Modifier.width(8.dp))
                                }
                                Box(Modifier.weight(1f)) { RecordingWaveform(level) }
                            } else {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Text(if (processing) appText(R.string.conversation_processing) else if (state == VoiceState.Saving) appText(R.string.saving) else appText(R.string.transcribing),
                                    Modifier.padding(start = 10.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    if (!active || recording) {
                        IconButton(enabled = canStart, onClick = if (recording) onStop else onStart, modifier = Modifier.size(48.dp)) {
                            AppIcon(if (recording) R.drawable.ic_stop else R.drawable.ic_mic,
                                if (recording) appText(R.string.stop_recording) else appText(R.string.start_recording))
                        }
                    } else {
                        Spacer(Modifier.width(12.dp))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModelDownloadCard(store: SpeechModelStore, standalone: Boolean = false, compact: Boolean = false) {
    val state by store.state.collectAsState()
var confirmRemoval by remember { mutableStateOf(false) }
if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
    title = { Text(appText(R.string.remove_speech)) },
    text = { Text(appText(R.string.remove_speech_description)) },
    confirmButton = { TextButton(onClick = { confirmRemoval = false; store.remove() }) { Text(appText(R.string.remove)) } },
    dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text(appText(R.string.cancel)) } })
if (state == ModelState.Ready) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(if (standalone) "SenseVoice Small" else appText(R.string.speech_model), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(if (standalone) appText(R.string.speech_ready) else appText(R.string.speech_small_ready), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { confirmRemoval = true }) { Text(appText(R.string.remove)) }
    }
    return
}
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!compact) {
            Text(if (standalone) "SenseVoice Small" else appText(R.string.speech_model), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(if (standalone) "240 MB" else "SenseVoice Small · 240 MB", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when (val current = state) {
            is ModelState.Downloading -> {
                LinearProgressIndicator(progress = { current.bytes.toFloat() / SpeechModelStore.SIZE },
                    modifier = Modifier.fillMaxWidth())
                Text(appText(R.string.download_progress, current.bytes / 1_000_000, 240), style = MaterialTheme.typography.bodySmall)
                if (!compact) Text(appText(R.string.keep_open), style = MaterialTheme.typography.bodySmall)
            }
            ModelState.Verifying -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(appText(R.string.checking_model))
            }
            else -> {
                if (current is ModelState.Failed) Text(localizedMessage(current.message), color = MaterialTheme.colorScheme.error)
                Button(onClick = store::download, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(if (current is ModelState.Failed) appText(R.string.redownload) else appText(R.string.download_model))
                }
            }
        }
    }
}

@Composable
internal fun RecordingWaveform(level: Float) {
    val latestLevel by rememberUpdatedState(level)
    val samples = remember { mutableStateListOf<Float>().apply { repeat(32) { add(0f) } } }
    val color = MaterialTheme.colorScheme.primary
    LaunchedEffect(Unit) {
        while (true) {
            delay(50)
            samples.removeAt(0)
            samples.add(sqrt(latestLevel.coerceIn(0f, 1f)))
        }
    }
    Canvas(Modifier.fillMaxWidth().height(32.dp)
        .semantics { contentDescription = appText(R.string.waveform) }) {
        val spacing = size.width / samples.size
        if (spacing <= 0f) return@Canvas
        val width = minOf(3.dp.toPx(), spacing * 0.65f)
        samples.forEachIndexed { index, amplitude ->
            val height = amplitude * (size.height - width)
            val x = spacing * (index + 0.5f)
            drawLine(color, Offset(x, (size.height - height) / 2),
                Offset(x, (size.height + height) / 2), width, StrokeCap.Round)
        }
    }
}
