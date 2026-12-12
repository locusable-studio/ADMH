package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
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
internal fun VoiceOptions(showAutoRecord: Boolean = true) {
    val context = LocalContext.current
    val value = options()
    if (showAutoRecord) OptionSwitch(appText(R.string.auto_record), "", value.autoRecord) {
        AssistantPreferences.save(context, value.copy(autoRecord = it))
    }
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
    colors: SwitchColors = SwitchDefaults.colors(), onChange: (Boolean) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth(), shape = settingsItemShape(),
        colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
        Row(Modifier.fillMaxWidth().toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyMedium)
                if (description.isNotEmpty()) com.locusable.admh.ui.components.AppSupportingText(description)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null, enabled = enabled, colors = colors)
        }
    }
}
