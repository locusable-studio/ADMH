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
    private val voice by lazy { ViewModelProvider(this)[VoiceViewModel::class.java] }
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isFinishing && capsulesReady.value && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            if (granted) voice.start() else voice.permissionDenied()
        }
    }

    private var permissionRequested = false
    private val windowReady = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val capsulesReady = kotlinx.coroutines.flow.MutableStateFlow(false)

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setWindowAnimations(0)
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
        windowReady.value = savedInstanceState != null
        enableEdgeToEdge()
        permissionRequested = savedInstanceState?.getBoolean("permissionRequested") ?: false
        setContent {
            CuipTheme {
                val ready by windowReady.collectAsState()
                CapsuleAssistant(voice, presentationReady = ready, onDismissing = { capsulesReady.value = false }, onShown = { capsulesReady.value = true }, onClose = { voice.cancelRecording(); finish() }, onSettings = {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                })
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                kotlinx.coroutines.flow.combine(voice.models.state, capsulesReady) { model, ready -> model to ready }.collect { (model, ready) ->
                    if (ready && model == ModelState.Ready) {
                        val granted = ContextCompat.checkSelfPermission(this@AssistActivity,
                            Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                        val state = voice.state.value
                        if (state == VoiceState.Idle ||
                            (granted && state is VoiceState.Failed && state.message.contains("权限"))) {
                            if (granted) voice.start()
                            else if (!permissionRequested) {
                                permissionRequested = true
                                microphone.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onEnterAnimationComplete() {
        super.onEnterAnimationComplete()
        windowReady.value = true
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionRequested", permissionRequested)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        if (!isChangingConfigurations) voice.cancelRecording()
        super.onStop()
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
    val halfScreen = (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp / 2f).dp
    val width by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (active && entered) halfScreen.coerceAtLeast(144.dp) else 48.dp,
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
                    Text(state.message, style = MaterialTheme.typography.bodySmall)
                    if (state.message.contains("权限")) TextButton(onClick = onSettings) { Text("打开应用设置") }
                }
            }
        }
        Surface(Modifier.width(width).height(48.dp).clickable(
            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null, onClick = {}).then(Modifier.semantics { contentDescription = "录音胶囊" }),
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
                            Text(if (state == VoiceState.Saving) "正在保存" else "正在转写",
                                Modifier.padding(start = 10.dp), maxLines = 1, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                IconButton(enabled = !active || state is VoiceState.Recording,
                    onClick = if (active) onStop else onStart, modifier = Modifier.size(48.dp)) {
                    AppIcon(if (active) R.drawable.ic_stop else R.drawable.ic_mic, if (active) "结束录音" else "开始录音")
                }
            }
        }
    }
}

@Composable
internal fun ModelDownloadCard(store: ModelStore) {
    val state by store.state.collectAsState()
var confirmRemoval by remember { mutableStateOf(false) }
if (confirmRemoval) AlertDialog(onDismissRequest = { confirmRemoval = false },
    title = { Text("移除语音模型？") },
    text = { Text("移除后无法进行本地语音识别。已保存的数据不受影响。") },
    confirmButton = { TextButton(onClick = { confirmRemoval = false; store.remove() }) { Text("移除") } },
    dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("取消") } })
if (state == ModelState.Ready) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("语音模型", style = MaterialTheme.typography.titleMedium)
            Text("SenseVoice Small · 已下载", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("用于本地语音识别", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = { confirmRemoval = true }) { Text("移除") }
    }
    return
}
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("语音模型", style = MaterialTheme.typography.titleMedium)
        Text("SenseVoice Small · 240 MB\n用于本地语音识别。")
        when (val current = state) {
            is ModelState.Downloading -> {
                LinearProgressIndicator(progress = { current.bytes.toFloat() / ModelStore.SIZE },
                    modifier = Modifier.fillMaxWidth())
                Text("已下载 ${current.bytes / 1_000_000} / 240 MB", style = MaterialTheme.typography.bodySmall)
                Text("请保持应用打开。", style = MaterialTheme.typography.bodySmall)
            }
            ModelState.Verifying -> {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text("正在校验模型")
            }
            else -> {
                if (current is ModelState.Failed) Text(current.message, color = MaterialTheme.colorScheme.error)
                Button(onClick = store::download, modifier = Modifier.fillMaxWidth()) {
                    Text(if (current is ModelState.Failed) "重新下载" else "下载模型")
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
        .semantics { contentDescription = "实时录音波形" }) {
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
