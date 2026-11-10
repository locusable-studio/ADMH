package com.locusable.cuip.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.data.settings.AssistantOptions
import com.locusable.cuip.data.settings.AssistantPreferences

@Composable
private fun options(): AssistantOptions {
    val context = LocalContext.current
    val revision by AssistantPreferences.revisions.collectAsState()
    return remember(context, revision) { AssistantPreferences.load(context) }
}

@Composable
internal fun VoiceOptions() {
    val context = LocalContext.current
    val value = options()
    OptionSwitch(appText(R.string.auto_record), "", value.autoRecord) {
        AssistantPreferences.save(context, value.copy(autoRecord = it))
    }
    OptionSwitch(appText(R.string.warm_model), appText(R.string.warm_description), value.warmSpeech) {
        AssistantPreferences.save(context, value.copy(warmSpeech = it))
    }
}

@Composable
private fun OptionSwitch(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (description.isNotEmpty()) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}
