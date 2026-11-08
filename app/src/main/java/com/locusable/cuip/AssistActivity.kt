package com.locusable.cuip

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import kotlinx.coroutines.delay
import kotlin.math.sqrt
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.content.ContextCompat
import android.content.pm.PackageManager
import kotlinx.coroutines.launch
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.theme.CuipTheme

class AssistActivity : ComponentActivity() {
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        startService(Intent(this, CuipVoiceService::class.java).setAction(CuipVoiceService.RESUME_AFTER_PERMISSION).putExtra("permissionDenied", !granted))
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) microphone.launch(Manifest.permission.RECORD_AUDIO)
    }
}

@Composable
internal fun VoiceCaptureContent(
    state: VoiceState, draft: String, level: Float,
    onStop: () -> Unit, onStart: () -> Unit, onSettings: () -> Unit
) {
    val active = state is VoiceState.Recording || state == VoiceState.Transcribing || state == VoiceState.Saving
    var entered by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val expandedWidth = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp * 0.5f).dp
    val width by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (active && entered) expandedWidth.coerceAtLeast(if (state is VoiceState.Recording) 144.dp else 240.dp) else 48.dp,
        animationSpec = androidx.compose.animation.core.tween(260), label = "recordingCapsuleWidth")
    val transcriptScroll = rememberScrollState()
    LaunchedEffect(draft, transcriptScroll.maxValue) {
        transcriptScroll.animateScrollTo(transcriptScroll.maxValue)
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (active && draft.isNotBlank()) {
            Surface(modifier = Modifier.clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null, onClick = {}), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Text(draft, Modifier.padding(12.dp).heightIn(max = 100.dp).verticalScroll(transcriptScroll), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (state is VoiceState.Failed) {
            Surface(modifier = Modifier.clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null, onClick = {}), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Column(Modifier.padding(12.dp)) {
                    Text(localizedMessage(state.message), style = MaterialTheme.typography.bodySmall)
                    if (state.message.contains("权限")) TextButton(onClick = onSettings) { Text(appText(R.string.open_app_settings)) }
                }
            }
        }
        Surface(Modifier.width(width).height(48.dp).clickable(
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null, onClick = {}).then(Modifier.semantics { contentDescription = appText(R.string.recording_capsule) }),
            shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, shadowElevation = 2.dp) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                if (active) {
                    Row(Modifier.weight(1f).clipToBounds().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (state is VoiceState.Recording) {
                            CircularProgressIndicator(progress = { state.remainingFraction }, modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Box(Modifier.weight(1f)) { RecordingWaveform(level) }
                        } else {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Text(if (state == VoiceState.Saving) appText(R.string.saving) else appText(R.string.transcribing),
                                Modifier.padding(start = 10.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                IconButton(enabled = !active || state is VoiceState.Recording,
                    onClick = if (active) onStop else onStart, modifier = Modifier.size(48.dp)) {
                    AppIcon(if (active) R.drawable.ic_stop else R.drawable.ic_mic, if (active) appText(R.string.stop_recording) else appText(R.string.start_recording))
                }
            }
        }
    }
}

@Composable
internal fun ModelDownloadCard(store: ModelStore, standalone: Boolean = false) {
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
        Text(if (standalone) "SenseVoice Small" else appText(R.string.speech_model), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(if (standalone) "240 MB" else "SenseVoice Small · 240 MB", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        when (val current = state) {
            is ModelState.Downloading -> {
                LinearProgressIndicator(progress = { current.bytes.toFloat() / ModelStore.SIZE },
                    modifier = Modifier.fillMaxWidth())
                Text(appText(R.string.download_progress, current.bytes / 1_000_000, 240), style = MaterialTheme.typography.bodySmall)
                Text(appText(R.string.keep_open), style = MaterialTheme.typography.bodySmall)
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
        val width = 3.dp.toPx()
        samples.forEachIndexed { index, amplitude ->
            val height = amplitude * (size.height - width)
            val x = spacing * (index + 0.5f)
            drawLine(color, Offset(x, (size.height - height) / 2),
                Offset(x, (size.height + height) / 2), width, StrokeCap.Round)
        }
    }
}
