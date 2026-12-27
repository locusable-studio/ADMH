package com.locusable.admh.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.MemoryVectorWorker
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.settings.AssistantOptions
import com.locusable.admh.data.settings.AssistantPreferences
import com.locusable.admh.symbols.EmbeddingModelState
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
private fun options(): AssistantOptions {
    val context = LocalContext.current
    val revision by AssistantPreferences.revisions.collectAsState()
    return remember(context, revision) { AssistantPreferences.load(context) }
}

@Composable
internal fun CaptureOptions() {
    val context = LocalContext.current
    val value = options()
    OptionSwitch(appText(R.string.j_resume),appText(R.string.j_resume_hint),value.resumeRecording) {
        AssistantPreferences.save(context,value.copy(resumeRecording=it))
    }
    SettingsDivider()
    OptionSwitch(appText(R.string.j_retain),appText(R.string.j_retain_hint),value.retainAudio) {
        AssistantPreferences.save(context,value.copy(retainAudio=it))
    }
    SettingsDivider()
    RecordingLocationSetting()
}

@Composable
internal fun VoiceOptions() {
    val context = LocalContext.current
    val value = options()
    OptionSwitch(appText(R.string.warm_model), appText(R.string.warm_description), value.warmSpeech) {
        AssistantPreferences.save(context, value.copy(warmSpeech = it))
    }
}

@Composable
internal fun SpeakerOptions() {
    val context = LocalContext.current
    val value = options()
    OptionSwitch(appText(R.string.warm_speaker_model), appText(R.string.warm_speaker_description), value.warmSpeaker) {
        AssistantPreferences.save(context, value.copy(warmSpeaker = it))
    }
}

@Composable
internal fun EmbeddingOptions() {
    val context = LocalContext.current
    val value = options()
    OptionSwitch(appText(R.string.warm_embedding_model), appText(R.string.warm_speaker_description), value.warmEmbedding) {
        AssistantPreferences.save(context, value.copy(warmEmbedding = it))
    }
}

@Composable
internal fun SemanticSearchOptions() {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val model by remember(context) { com.locusable.admh.symbols.EmbeddingModelStore.get(context) }.state.collectAsState()
    val revision by MemoryVectors.changes.collectAsState()
    val transcripts by com.locusable.admh.data.memory.MemoryStore.changes.collectAsState()
    val journal by com.locusable.admh.data.memory.JournalVectors.changes.collectAsState()
    var enabled by remember { mutableStateOf(MemoryVectors.enabled(context)) }
    var progress by remember { mutableStateOf<Pair<Int,Int>?>(null) }
    var loadFailed by remember { mutableStateOf(false) }
    var rebuildFailed by remember { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    val indexing by remember(context) {
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(MemoryVectorWorker.WORK_NAME).map { jobs ->
            jobs.any { it.state == WorkInfo.State.RUNNING || (it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount == 0) }
        }
    }.collectAsState(initial = false)
    LaunchedEffect(revision,transcripts,journal) {
        try {
            progress = MemoryVectors.progress(context)
            loadFailed = false
        }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { loadFailed = true }
    }
    OptionSwitch(appText(R.string.j_semantic),"",enabled) {
        com.locusable.admh.data.settings.memoryDisplayPreferences(context).edit().putBoolean("semantic-search",it).apply()
        enabled=it
        if (it) MemoryVectorWorker.enqueue(context)
    }
    val status = when {
        rebuildFailed -> appText(R.string.j_rebuild_failed)
        loadFailed -> appText(R.string.j_failed)
        else -> progress?.let { appText(R.string.j_indexed, it.first, it.second) }
    }
    SettingsDivider()
    SettingsRow(appText(R.string.j_rebuild), status, navigates = false,
        enabled = enabled && model == EmbeddingModelState.Ready && !submitting && !indexing) {
        if (submitting) return@SettingsRow
        submitting = true
        rebuildFailed = false
        scope.launch {
            try { MemoryVectors.rebuild(context) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { rebuildFailed = true }
            finally { submitting = false }
        }
    }
}
