package com.locusable.admh.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.admh.R
import com.locusable.admh.AppLanguage
import com.locusable.admh.appText
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences
import com.locusable.admh.speaker.*
import com.locusable.admh.ui.components.*
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

// Keep completed samples in memory across rotation, never in a saved-state bundle.
private class EnrollmentDraft {
    var profileTime: Long? = null
    var recordingMode by mutableStateOf(true)
    var recordings by mutableStateOf(emptyList<FloatArray>())
    var vector by mutableStateOf<FloatArray?>(null)

    fun bind(profile: SpeakerProfile?) {
        if (profileTime == profile?.createdAt) return
        profileTime = profile?.createdAt
        recordingMode = profile == null || profile.embedding.isEmpty()
        recordings = emptyList()
        vector = null
    }
}

@Composable
internal fun SpeakersScreen(padding: PaddingValues, onModel: () -> Unit) {
    val draft = retain { EnrollmentDraft() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by SpeakerStore.changes.collectAsState()
    var profile by remember { mutableStateOf<SpeakerProfile?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf(false) }
    var deletingBusy by remember { mutableStateOf(false) }
    var deleteFailed by remember { mutableStateOf(false) }
    LaunchedEffect(revision, retry) {
        try {
            profile = SpeakerStore.currentSelf(context)
            draft.bind(profile)
            loaded = true
            loadFailed = false
        }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true }
    }
    SettingsPage(appText(R.string.speakers), padding) {
        val state by remember { SpeakerModelStore.get(context) }.state.collectAsState()
        SettingsGroup {
            OptionSwitch(appText(R.string.speaker_recognition), appText(R.string.speaker_recognition_hint),
                rememberSpeakerRecognitionEnabled()) { SpeakerRecognitionPreferences.setEnabled(context, it) }
            if (state != SpeakerModelState.Ready) {
                SettingsDivider()
                SettingsRow(appText(R.string.j_no_model), onClick = onModel)
            }
        }
        if (loadFailed) AppRetryButton { retry++ }
        else if (loaded) key(profile?.id, profile?.createdAt) {
            SpeakerEditor(profile, draft, onDelete = if (profile == null) null else { {
                deleteFailed = false
                deleting = true
            } })
        }
    }
    if (deleting) {
        AppDialog(
            title = appText(R.string.speaker_delete),
            onDismissRequest = { deleting = false }, dismissible = !deletingBusy,
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appText(R.string.speaker_delete_hint))
                if (deleteFailed) {
                    Text(appText(R.string.delete_failed),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            } },
            confirmButton = { Button(enabled = !deletingBusy, elevation = null,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError), onClick = {
                deletingBusy = true
                deleteFailed = false
                scope.launch {
                    try { SpeakerStore.deleteSelf(context); deleting = false }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { deleteFailed = true }
                    finally { deletingBusy = false }
                }
            }) { Text(appText(R.string.delete)) } },
            dismissButton = { TextButton(enabled = !deletingBusy, onClick = { deleting = false }) { Text(appText(R.string.cancel)) } })
    }
}

@Composable
private fun SpeakerEditor(profile: SpeakerProfile?, draft: EnrollmentDraft, onDelete: (() -> Unit)?) {
    val passages = remember {
        listOf(
            R.string.speaker_passage_1_source to R.string.speaker_passage_1,
            R.string.speaker_passage_2_source to R.string.speaker_passage_2,
            R.string.speaker_passage_3_source to R.string.speaker_passage_3,
        )
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var recordingMode by draft::recordingMode
    var recordedAudio by remember { mutableStateOf<FloatArray?>(null) }
    var recordings by draft::recordings
    var vector by draft::vector
    var error by remember { mutableStateOf<String?>(null) }
    var session by remember { mutableStateOf<SpeakerEnrollment.Session?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var epoch by remember { mutableLongStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var permission by rememberMicrophoneAllowed()
    val model by remember { SpeakerModelStore.get(context) }.state.collectAsState()
    fun abort() {
        epoch++
        job?.cancel()
        session?.close()
        session = null; recordedAudio = null; busy = false; checking = false; recording = false; saving = false
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !saving && (busy || session != null)) {
                abort()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); abort() }
    }
    if (profile != null && !recordingMode && vector == null) {
        val locale = AppLanguage.locale()
        val recordedAt = remember(profile.createdAt, locale) {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                .withLocale(locale)
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(profile.createdAt))
        }
        VoiceprintStatus(
            title = appText(R.string.speaker_enrolled),
            description = appText(R.string.speaker_manage),
            detail = appText(R.string.speaker_recorded_at, recordedAt),
        )
        OutlinedButton(onClick = { recordingMode = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = AppShapes.control) {
            Text(appText(R.string.speaker_rerecord))
        }
    }
    if (recordingMode && vector == null) {
        AppPanel {
            SettingsLabel(appText(R.string.speaker_recording_progress, recordings.size + 1, passages.size))
            AppStepIndicator(recordings.size, passages.size, Modifier.padding(vertical = 12.dp))
            VoiceprintWaveform(session.takeIf { recording })
            HorizontalDivider(Modifier.padding(bottom = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
            val (source, passage) = passages[recordings.size]
            Text(appText(source), style = MaterialTheme.typography.titleSmall)
            Text(appText(passage), Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
        }
        if (!permission) SettingsGroup { MicrophonePermissionRow(permission) { permission = it } }
        AppPrimaryButton(appText(if (checking) R.string.speaker_checking else if (recording) R.string.speaker_finish_recording else if (recordedAudio != null) R.string.speaker_retry_check else R.string.speaker_record),
            enabled = permission && (!busy || recording) && model == SpeakerModelState.Ready) {
            if (recording) { session?.finishPart(); recording = false; return@AppPrimaryButton }
            val token = ++epoch
            error = null
            busy = true
            job = scope.launch {
                var owned: SpeakerEnrollment.Session? = null
                try {
                    val audio = recordedAudio ?: run {
                        val active = session ?: SpeakerEnrollment.begin().also { session = it }
                        owned = active
                        active.startPart()
                        recording = true
                        withContext(Dispatchers.IO) { SpeakerEnrollment.collect(context, active) }
                    }
                    ensureActive()
                    if (epoch != token) return@launch
                    recordedAudio = audio
                    owned?.close(); session = null
                    checking = true
                    val result = SpeakerEngine.enroll(context, audio)
                    ensureActive()
                    if (epoch == token) {
                        val updated = recordings + result
                        if (updated.size == passages.size) {
                            vector = consistentEnrollment(updated)
                            if (vector == null) {
                                recordings = emptyList()
                                error = appText(R.string.speaker_inconsistent)
                            }
                        } else {
                            recordings = updated
                        }
                        recordedAudio = null
                    }
                } catch (e: CancellationException) {
                    owned?.close()
                    if (epoch == token) { session = null; recordedAudio = null }
                    if (e !is TimeoutCancellationException) throw e
                    if (epoch == token) error = appText(R.string.speaker_microphone_busy)
                } catch (e: Exception) {
                    owned?.close()
                    if (epoch == token) {
                        session = null
                        error = when (e) {
                            is SpeakerCheckBusy -> appText(R.string.speaker_check_busy)
                            is SpeakerCheckTimeout -> appText(R.string.speaker_check_timeout)
                            is IllegalStateException -> e.message
                            else -> null
                        } ?: appText(R.string.speaker_check_failed)
                        if (error == appText(R.string.speaker_too_short)) {
                            recordedAudio = null
                        }
                    }
                } catch (_: LinkageError) {
                    owned?.close()
                    if (epoch == token) { session = null; error = appText(R.string.speaker_check_failed) }
                } finally { if (epoch == token) { busy = false; checking = false; recording = false } }
            }
        }
    }
    if (vector != null) VoiceprintStatus(
        title = appText(R.string.speaker_checked),
        description = appText(R.string.speaker_ready),
    )
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    if (vector != null || recordedAudio != null) OutlinedButton(onClick = {
        if (vector != null) recordings = emptyList()
        vector = null
        recordedAudio = null
        error = null
    }, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = AppShapes.control) {
        Text(appText(R.string.speaker_rerecord))
    }
    if (vector != null) AppPrimaryButton(appText(if (saving) R.string.saving else R.string.save), enabled = !busy && vector != null) {
        val token = ++epoch
        val savedVector = checkNotNull(vector)
        saving = true
        busy = true
        job = scope.launch {
            try { SpeakerStore.saveSelf(context, appText(R.string.speaker_me), savedVector); MemorySpeakerJobs.kick(context); if (epoch == token) recordingMode = false }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == token) error = appText(R.string.save_failed) }
            finally { if (epoch == token) { busy = false; saving = false } }
        }
    }
    if (onDelete != null && !recordingMode && vector == null) {
        SettingsGroup {
            SettingsRow(appText(R.string.speaker_delete), enabled = !busy && session == null,
                titleColor = MaterialTheme.colorScheme.error, navigates = false, onClick = onDelete)
        }
    }
}

@Composable
private fun VoiceprintWaveform(session: SpeakerEnrollment.Session?) {
    val levels = remember(session) { mutableStateOf(List(28) { 0f }) }
    if (session != null) {
        LaunchedEffect(session) {
            while (isActive) {
                levels.value = levels.value.drop(1) + session.audioLevel()
                delay(50)
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val color = if (session != null) colors.error else colors.onSurfaceVariant
    val wave = if (session != null) color else colors.outline.copy(alpha = .6f)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            appText(if (session != null) R.string.speaker_recording_now else R.string.speaker_waveform),
            color = color,
            style = MaterialTheme.typography.labelLarge,
        )
        Canvas(Modifier.fillMaxWidth().height(40.dp)) {
            val history = levels.value
            val spacing = size.width / history.size
            val stroke = minOf(3.dp.toPx(), spacing * 0.55f)
            history.forEachIndexed { index, level ->
                val x = (index + 0.5f) * spacing
                val amplitude = kotlin.math.sqrt((level * 6f).coerceIn(0f, 1f))
                val halfHeight = (size.height - stroke) * 0.5f * (0.04f + 0.96f * amplitude)
                drawLine(wave, Offset(x, center.y - halfHeight), Offset(x, center.y + halfHeight),
                    strokeWidth = stroke, cap = StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun VoiceprintStatus(title: String, description: String, detail: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        val accent = MaterialTheme.colorScheme.primary
        Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = accent)
            AppSupportingText(description)
            if (detail != null) AppSupportingText(detail)
        }
    }
}
