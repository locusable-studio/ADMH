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
        if (granted) voice.start() else voice.permissionDenied()
    }

    private var permissionRequested = false

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionRequested = savedInstanceState?.getBoolean("permissionRequested") ?: false
        setContent {
            CuipTheme {
                val model by voice.models.state.collectAsState()
                val state by voice.state.collectAsState()
                val level by voice.level.collectAsState()
                val draft by voice.draft.collectAsState()
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    val contentMaxHeight = (maxHeight * 0.85f).coerceAtMost(560.dp)
                    ModalBottomSheet(
                        onDismissRequest = { voice.stop(); finish() },
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                        if (model != ModelState.Ready) {
                            Column(Modifier.fillMaxWidth().heightIn(max = contentMaxHeight)
                                .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp)) {
                                ModelDownloadCard(voice.models)
                            }
                        } else {
                            VoiceCaptureContent(state, draft, level, voice::stop, voice::start, onSettings = {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.parse("package:$packageName")))
                            }, maxHeight = contentMaxHeight)
                        }
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                voice.models.state.collect { model ->
                    if (model == ModelState.Ready) {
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

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("permissionRequested", permissionRequested)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        if (!isChangingConfigurations) voice.interruptRecording()
        super.onStop()
    }
}

@Composable
internal fun VoiceCaptureContent(
    state: VoiceState,
    draft: String,
    level: Float,
    onStop: () -> Unit,
    onStart: () -> Unit,
    onSettings: () -> Unit,
    maxHeight: androidx.compose.ui.unit.Dp = 560.dp
) {
    key(state::class) {
        val title = when (state) {
            is VoiceState.Recording -> "正在录音"
            VoiceState.Transcribing -> "正在转写"
            VoiceState.Saving -> "正在保存"
            is VoiceState.Result -> "已保存"
            is VoiceState.Empty -> "未生成记录"
            is VoiceState.Failed -> "录音未完成"
            VoiceState.Idle -> "准备录音"
        }
        val busy = state == VoiceState.Transcribing || state == VoiceState.Saving || state == VoiceState.Idle
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = maxHeight)
            .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                else Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_mic), null,
                    Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
            val transcript = when (state) {
                is VoiceState.Result -> state.text
                else -> draft
            }
            val bodyScroll = rememberScrollState()
            LaunchedEffect(transcript, bodyScroll.maxValue) {
                if (state is VoiceState.Recording || busy) bodyScroll.scrollTo(bodyScroll.maxValue)
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 220.dp)
                .verticalScroll(bodyScroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (state) {
                    is VoiceState.Empty -> Text(state.message, style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    is VoiceState.Failed -> {
                        Text(state.message, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (transcript.isNotBlank()) SelectionContainer { Text(transcript, style = MaterialTheme.typography.bodyLarge) }
                    }
                    else -> {
                        if (transcript.isNotBlank()) SelectionContainer {
                            Text(transcript, style = MaterialTheme.typography.bodyLarge)
                        } else Text(if (state is VoiceState.Recording) "说出要记录的内容" else "正在准备",
                            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            when (state) {
                is VoiceState.Recording -> Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    RecordingWaveform(level)
                    RecordingCountdown(state, onStop)
                }
                is VoiceState.Result -> ContinueRecordingButton("继续录音", onStart)
                is VoiceState.Empty -> ContinueRecordingButton("重新录音", onStart)
                is VoiceState.Failed -> {
                    if (state.message.contains("权限")) FilledTonalButton(onClick = onSettings,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("打开应用设置") }
                    else ContinueRecordingButton("重新录音", onStart)
                }
                else -> Unit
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
private fun RecordingWaveform(level: Float) {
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

@Composable
private fun RecordingCountdown(state: VoiceState.Recording, onStop: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(Modifier.size(104.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val stroke = 4.dp.toPx()
            val inset = stroke / 2
            drawCircle(track, radius = size.minDimension / 2 - inset, style = Stroke(stroke))
            drawArc(color, startAngle = -90f, sweepAngle = 360f * state.remainingFraction,
                useCenter = false, topLeft = Offset(inset, inset),
                size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                style = Stroke(stroke, cap = StrokeCap.Round))
        }
        FilledTonalButton(onClick = onStop, shape = CircleShape,
            contentPadding = PaddingValues(12.dp),
            modifier = Modifier.padding(10.dp).sizeIn(minWidth = 84.dp, minHeight = 84.dp).semantics {
                contentDescription = "结束录音"
            }) {
            Text("结束", modifier = Modifier.clearAndSetSemantics { },
                style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun ContinueRecordingButton(label: String, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        AppIcon(R.drawable.ic_mic)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}
