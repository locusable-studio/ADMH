package com.locusable.admh.ui.settings

import kotlinx.coroutines.launch
import com.locusable.admh.data.memory.MemoryVectors
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.locusable.admh.ui.components.rowFeedback
import androidx.compose.ui.draw.scale
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.AssistantOptions
import com.locusable.admh.data.settings.AssistantPreferences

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
    OptionSwitch(appText(R.string.j_retain),appText(R.string.j_retain_hint),value.retainAudio) {
        AssistantPreferences.save(context,value.copy(retainAudio=it))
    }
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
internal fun OptionSwitch(title: String, description: String, checked: Boolean, enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val shape = settingsItemShape()
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().settingsItemBackground(shape).rowFeedback(source)
        .toggleable(value = checked, interactionSource = source, indication = null, enabled = enabled, role = Role.Switch) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            onChange(it)
        }
        .heightIn(min = 56.dp).padding(horizontal = settingsItemInset(), vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            if (description.isNotEmpty()) com.locusable.admh.ui.components.AppSupportingText(description)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.scale(0.83f))
    }
}

@Composable
internal fun SemanticSearchOptions() {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val model by remember(context) { com.locusable.admh.symbols.EmbeddingModelStore.get(context) }.state.collectAsState()
    val revision by MemoryVectors.changes.collectAsState()
    val transcripts by com.locusable.admh.data.memory.MemoryStore.changes.collectAsState()
    var enabled by remember { mutableStateOf(MemoryVectors.enabled(context)) }
    var progress by remember { mutableStateOf<Pair<Int,Int>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(revision,transcripts) {
        try { progress=MemoryVectors.progress(context) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed=true }
    }
    OptionSwitch(appText(R.string.j_semantic),"",enabled) {
        com.locusable.admh.data.settings.memoryDisplayPreferences(context).edit().putBoolean("semantic-search",it).apply()
        enabled=it
        if (it) com.locusable.admh.capture.MemoryVectorWorker.enqueue(context)
    }
    SettingsRow(appText(R.string.j_rebuild),if (failed) appText(R.string.j_failed)
        else progress?.let { appText(R.string.j_indexed,it.first,it.second) },
        enabled=enabled && model==com.locusable.admh.symbols.EmbeddingModelState.Ready) {
        scope.launch {
            failed=false
            try { MemoryVectors.rebuild(context) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { failed=true }
        }
    }
}
