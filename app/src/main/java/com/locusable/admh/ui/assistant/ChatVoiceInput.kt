package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.*
import androidx.compose.ui.unit.dp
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
    LaunchedEffect(finishRequested, session) {
        if (finishRequested) session?.finishPart()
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
            val limit = launch { delay(60_000); owned.finishPart() }
            val emitted = try {
                com.locusable.admh.speech.LiveVoiceInput.transcribe(context, owned,
                    onAudioFinished = { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { session = null; transcribing = true } },
                    onText = { text -> result(text) })
            } finally { limit.cancel() }
            if (emitted) complete() else failure(appText(R.string.chat_voice_empty))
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
    Surface(shape = com.locusable.admh.ui.components.AppShapes.container) {
        androidx.compose.foundation.layout.Row(
            androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text(appText(if (transcribing || finishRequested) R.string.chat_voice_transcribing else R.string.chat_voice_listening),
                modifier = androidx.compose.ui.Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = onDismiss) {
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_close, appText(R.string.cancel))
            }
        }
    }
}
