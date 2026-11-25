package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speaker.SpeakerEnrollment
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun ChatVoiceInput(finishRequested: Boolean, onDismiss: () -> Unit, onResult: (String) -> Unit, onComplete: () -> Unit, onError: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val dismiss by rememberUpdatedState(onDismiss)
    val result by rememberUpdatedState(onResult)
    val failure by rememberUpdatedState(onError)
    val complete by rememberUpdatedState(onComplete)
    val permitted = remember { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    var session by remember { mutableStateOf<SpeakerEnrollment.Session?>(null) }
    var transcribing by remember { mutableStateOf(false) }
    var remainingSeconds by remember { mutableIntStateOf(30) }
    var timedOut by remember { mutableStateOf(false) }
    val finishing = finishRequested || timedOut
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) dismiss() else failure(appText(R.string.microphone_denied))
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) dismiss()
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); session?.close() }
    }
    LaunchedEffect(finishing, session) {
        if (finishing) session?.finishPart()
    }
    LaunchedEffect(Unit) {
        val model = SpeechModelStore.get(context)
        if (model.state.value != ModelState.Ready) {
            failure(appText(R.string.capture_model_required))
            return@LaunchedEffect
        }
        if (!permitted) {
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return@LaunchedEffect
        }
        var owned: SpeakerEnrollment.Session? = null
        try {
            owned = SpeakerEnrollment.begin()
            owned.startPart()
            session = owned
            val limit = launch {
                val deadline = android.os.SystemClock.elapsedRealtime() + 30_000L
                while (true) {
                    val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                    remainingSeconds = ((remaining.coerceAtLeast(0) + 999) / 1_000).toInt()
                    if (remaining <= 0) break
                    delay(minOf(remaining, 1_000L))
                }
                timedOut = true
            }
            try {
                com.locusable.admh.speech.LiveVoiceInput.transcribe(context, owned,
                    onAudioFinished = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { session = null; transcribing = true } },
                    onText = { text -> result(text) })
            } finally { limit.cancel() }
            complete()
        } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
            failure(appText(R.string.chat_voice_failed))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure(appText(R.string.chat_voice_failed))
        } catch (_: LinkageError) {
            failure(appText(R.string.chat_voice_failed))
        } finally { owned?.close(); session = null }
    }
    Surface(shape = androidx.compose.foundation.shape.CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 2.dp) {
    Row(
        androidx.compose.ui.Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (transcribing || finishing) {
            CircularProgressIndicator(modifier = androidx.compose.ui.Modifier.size(14.dp), strokeWidth = 1.5.dp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_mic), contentDescription = null,
                modifier = androidx.compose.ui.Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(appText(if (transcribing || finishing) R.string.chat_voice_transcribing else R.string.chat_voice_listening),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!transcribing && !finishing) {
            Text("0:%02d".format(java.util.Locale.ROOT, remainingSeconds),
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    }
}
