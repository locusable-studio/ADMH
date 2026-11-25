package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.StoragePreferences
import com.locusable.admh.speaker.SpeakerModelState
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.symbols.EmbeddingModelState
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.ui.components.AppShapes

private data class ModelUpdate(val key: String, val version: String, val name: Int)

@Composable
internal fun ModelUpdateNotice(speech: SpeechModelStore, onOpenModels: () -> Unit) {
    val context = LocalContext.current
    val embedding = remember(context) { EmbeddingModelStore.get(context) }
    val speaker = remember(context) { SpeakerModelStore.get(context) }
    val speechState by speech.state.collectAsState()
    val embeddingState by embedding.state.collectAsState()
    val speakerState by speaker.state.collectAsState()
    val preferences = remember(context) { StoragePreferences.get(context, "model-updates") }
    var dismissed by remember(preferences) { mutableStateOf(preferences.all) }
    val updates = buildList {
        if (speechState != ModelState.Ready && speech.updateAvailable)
            add(ModelUpdate("speech", SpeechModelStore.VERSION, R.string.speech_model))
        if (embeddingState != EmbeddingModelState.Ready && embedding.updateAvailable)
            add(ModelUpdate("embedding", EmbeddingModelStore.VERSION, R.string.embedding_model))
        if (speakerState != SpeakerModelState.Ready && speaker.updateAvailable)
            add(ModelUpdate("speaker", SpeakerModelStore.VERSION, R.string.speaker_model))
    }.filter { dismissed[it.key] != it.version }
    if (updates.isEmpty()) return

    Surface(Modifier.fillMaxWidth(), shape = AppShapes.container,
        color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp)) {
            Text(appText(R.string.local_model_updates_available), style = MaterialTheme.typography.titleSmall)
            Text(updates.joinToString(appText(R.string.model_update_name_separator)) { appText(it.name) },
                style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = {
                    val editor = preferences.edit()
                    updates.forEach { editor.putString(it.key, it.version) }
                    if (editor.commit()) dismissed = preferences.all
                }) { Text(appText(R.string.dismiss_model_update_notice)) }
                TextButton(onClick = onOpenModels) { Text(appText(R.string.models)) }
            }
        }
    }
}
