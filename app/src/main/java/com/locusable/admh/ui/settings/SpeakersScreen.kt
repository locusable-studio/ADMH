package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.speaker.*
import com.locusable.admh.ui.components.*
import kotlinx.coroutines.*

@Composable
internal fun SpeakersScreen(padding: PaddingValues, editingId: String?, onEdit: (String?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val revision by SpeakerStore.changes.collectAsState()
    val model by remember { SpeakerModelStore.get(context) }.state.collectAsState()
    var profiles by remember { mutableStateOf(emptyList<SpeakerProfile>()) }
    var loaded by remember { mutableStateOf(false) }
    var loadFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<SpeakerProfile?>(null) }
    var deletingBusy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(revision, retry) {
        try { profiles = SpeakerStore.list(context); loaded = true; loadFailed = false }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true }
    }
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(padding),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(appText(if (editingId == null) R.string.speakers else if (editingId.isEmpty()) R.string.speaker_add else R.string.speaker_edit))
        if (loadFailed) AppErrorState(appText(R.string.read_failed)) { retry++ }
        if (editingId != null && (editingId.isEmpty() || loaded)) {
            val selected = profiles.firstOrNull { it.id == editingId }
            if (editingId.isNotEmpty() && selected == null) {
                AppErrorState(appText(R.string.read_failed)) { onEdit(null) }
            } else key(editingId) {
                SpeakerEditor(selected, onCancel = { onEdit(null) }, onSaved = { onEdit(null) },
                    onDelete = selected?.let { { error = ""; deleting = it } })
            }
        } else if (editingId == null) {
            if (loaded && profiles.isEmpty()) AppEmptyState(appText(R.string.speaker_empty))
            if (profiles.isNotEmpty()) SettingsGroup {
                profiles.forEach { profile ->
                    SettingsRow(profile.name, if (profile.isSelf) appText(R.string.speaker_self) else
                        java.time.Instant.ofEpochMilli(profile.createdAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString(),
                        R.drawable.ic_mic) { onEdit(profile.id) }
                }
            }
            AppPrimaryButton(appText(R.string.speaker_add), enabled = model == SpeakerModelState.Ready) { onEdit("") }
        }
    }
    deleting?.let { profile ->
        AlertDialog(onDismissRequest = { if (!deletingBusy) deleting = null },
            title = { Text(appText(R.string.speaker_delete)) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(appText(R.string.speaker_delete_hint))
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
            } },
            confirmButton = { TextButton(enabled = !deletingBusy, onClick = {
                deletingBusy = true
                scope.launch {
                    try { SpeakerStore.delete(context, profile.id); deleting = null; onEdit(null) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = appText(R.string.speaker_delete_failed) }
                    finally { deletingBusy = false }
                }
            }) { Text(appText(R.string.speaker_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(enabled = !deletingBusy, onClick = { deleting = null }) { Text(appText(R.string.cancel)) } })
    }
}

@Composable
private fun SpeakerEditor(profile: SpeakerProfile?, onCancel: () -> Unit, onSaved: () -> Unit, onDelete: (() -> Unit)?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current
    var name by rememberSaveable { mutableStateOf(profile?.name.orEmpty()) }
    var self by rememberSaveable { mutableStateOf(profile?.isSelf ?: false) }
    var recordingMode by remember { mutableStateOf(profile == null || profile.embedding.isEmpty()) }
    var recordedAudio by remember { mutableStateOf<FloatArray?>(null) }
    var vector by remember { mutableStateOf<FloatArray?>(null) }
    var session by remember { mutableStateOf<SpeakerEnrollment.Session?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var epoch by remember { mutableLongStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var permission by rememberMicrophoneAllowed()
    val model by remember { SpeakerModelStore.get(context) }.state.collectAsState()
    fun abort() {
        epoch++
        job?.cancel()
        session?.close()
        session = null; recordedAudio = null; vector = null; busy = false; checking = false; recording = false; saving = false
    }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !saving && (busy || session != null)) {
                abort(); error = appText(R.string.speaker_interrupted)
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); abort() }
    }
    AppTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true,
        label = { Text(appText(R.string.speaker_name)) })
    SettingsGroup { OptionSwitch(appText(R.string.speaker_self), appText(R.string.speaker_self_hint), self, enabled = !busy) { self = it } }
    if (profile != null && !recordingMode) OutlinedButton(onClick = { recordingMode = true }, modifier = Modifier.fillMaxWidth()) {
        Text(appText(R.string.speaker_rerecord))
    }
    if (recordingMode && vector == null) {
        AppDescription(appText(R.string.speaker_read_hint))
        Surface(shape = AppShapes.container, color = settingsContainerColor()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(appText(R.string.speaker_read_passage), style = MaterialTheme.typography.titleMedium)
                Text(appText(R.string.speaker_passage))
            }
        }
        if (!permission) SettingsGroup { MicrophonePermissionRow(permission) { permission = it } }
        AppPrimaryButton(appText(if (checking) R.string.speaker_checking else if (recording) R.string.speaker_finish_recording else if (recordedAudio != null) R.string.speaker_retry_check else R.string.speaker_record),
            enabled = permission && (!busy || recording) && model == SpeakerModelState.Ready) {
            if (recording) { session?.finishPart(); recording = false; return@AppPrimaryButton }
            val token = ++epoch
            busy = true; error = ""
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
                    if (epoch == token) { vector = result; recordedAudio = null }
                } catch (_: SpeakerCheckTimeout) {
                    if (epoch == token) error = appText(R.string.speaker_check_timeout)
                } catch (_: SpeakerCheckBusy) {
                    if (epoch == token) error = appText(R.string.speaker_check_busy)
                } catch (e: CancellationException) {
                    owned?.close()
                    if (epoch == token) { session = null; recordedAudio = null
                        if (e is TimeoutCancellationException) error = appText(R.string.speaker_microphone_busy) }
                    if (e !is TimeoutCancellationException) throw e
                } catch (e: Exception) {
                    owned?.close()
                    if (epoch == token) { error = com.locusable.admh.localizedMessage(e.message ?: appText(R.string.speaker_interrupted)); session = null }
                } catch (_: LinkageError) {
                    owned?.close()
                    if (epoch == token) { error = appText(R.string.speaker_check_failed); session = null }
                } finally { if (epoch == token) { busy = false; checking = false; recording = false } }
            }
        }
    }
    if (vector != null || recordedAudio != null) OutlinedButton(onClick = { vector = null; recordedAudio = null; error = "" }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text(appText(R.string.speaker_rerecord))
    }
    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    AppPrimaryButton(appText(if (saving) R.string.saving else R.string.speaker_save), enabled = !busy && name.isNotBlank() && (!recordingMode || vector != null)) {
        val token = ++epoch
        val savedName = name; val savedVector = vector; val savedSelf = self
        saving = true
        busy = true; error = ""
        job = scope.launch {
            try { SpeakerStore.save(context, profile?.id, savedName, savedVector, savedSelf); if (epoch == token) onSaved() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (epoch == token) error = appText(R.string.speaker_save_failed) }
            finally { if (epoch == token) { busy = false; saving = false } }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(enabled = !saving, onClick = { abort(); onCancel() }) { Text(appText(R.string.cancel)) }
        if (onDelete != null) TextButton(enabled = !busy && session == null, onClick = onDelete) {
            Text(appText(R.string.speaker_delete), color = MaterialTheme.colorScheme.error)
        }
    }
}
