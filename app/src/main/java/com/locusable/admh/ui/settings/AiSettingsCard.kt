package com.locusable.admh.ui.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.AiProvider
import com.locusable.admh.appText
import com.locusable.admh.ui.common.AppIcon
import com.locusable.admh.ui.components.*

@Composable
internal fun rememberAiEditor(profile: AiProfile = AiProfile.GENERAL): AiSettingsViewModel {
    val activity = LocalActivity.current as ComponentActivity
    return remember(activity, profile) {
        ViewModelProvider(activity)["ai-editor-${profile.name}", AiSettingsViewModel::class.java].also { it.initialize(profile) }
    }
}

@Composable
internal fun AiSettingsCard(profile: AiProfile = AiProfile.GENERAL) {
    val editor = rememberAiEditor(profile)
    val focus = LocalFocusManager.current
    val enabled = !editor.loading && editor.action == null && !editor.unreadable
    val complete = editor.baseUrl.isNotBlank() && editor.model.isNotBlank() && editor.apiKey.isNotBlank()
    Column {
        AppSupportingText(appText(R.string.j_usage_hint))
        if (editor.unreadable) {
            Text(appText(R.string.j_recover_config), Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            OutlinedButton(editor::reconfigure, enabled = !editor.loading) { Text(appText(R.string.j_configure_again)) }
        }
        val fieldLabel = Modifier.padding(top = 16.dp, bottom = 6.dp)
        SettingsLabel(appText(R.string.ai_base_url), fieldLabel)
        Box {
            var expanded by remember { mutableStateOf(false) }
            fun chooseProvider() {
                focus.clearFocus()
                expanded = true
            }
            val custom = editor.provider == AiProvider.CUSTOM
            val label = appText(R.string.ai_base_url)
            if (custom) {
                val endpointSuffix = "/${profile.endpointPath}"
                val hasEndpointSuffix = editor.baseUrl.trim().trimEnd('/').endsWith(endpointSuffix)
                AppTextField(value = editor.baseUrl, onValueChange = { editor.edit(url = it) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                    enabled = enabled, singleLine = true,
                    suffix = if (hasEndpointSuffix) null else ({ Text(endpointSuffix, maxLines = 1) }),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    trailingIcon = {
                        IconButton(::chooseProvider, enabled = enabled) { AppIcon(R.drawable.ic_expand, label) }
                    })
            } else {
                Surface(onClick = ::chooseProvider, enabled = enabled, shape = AppShapes.control,
                    color = settingsContainerColor(), contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(editor.baseUrl, Modifier.weight(1f))
                        AppIcon(R.drawable.ic_expand, label)
                    }
                }
            }
            if (expanded) SettingsChoiceDialog(
                label, AiProvider.entries.map { it.label ?: appText(R.string.ai_custom_provider) },
                editor.provider.ordinal, { expanded = false },
            ) { editor.selectProvider(AiProvider.entries[it]) }
        }
        SettingsLabel(appText(R.string.model_name), fieldLabel)
        AppTextField(value = editor.model, onValueChange = { editor.edit(name = it) },
            singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = appText(R.string.model_name) })
        SettingsLabel(appText(R.string.api_key), fieldLabel)
        AppTextField(value = editor.apiKey, onValueChange = { editor.edit(key = it) },
            singleLine = true, enabled = enabled, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = appText(R.string.api_key) })
        FlowRow(Modifier.padding(top = 8.dp), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { focus.clearFocus(); editor.verify() }, enabled = enabled && complete,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = settingsContainerColor(),
                    contentColor = MaterialTheme.colorScheme.onSurface)) {
                Text(if (editor.loading) appText(R.string.loading_config) else editor.action ?: appText(R.string.verify))
            }
            if (editor.verified && editor.failure == null && editor.action == null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppIcon(R.drawable.ic_granted)
                    Text(appText(R.string.verified), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        editor.failure?.let {
            Text(it, Modifier.fillMaxWidth().padding(top = 4.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
        }
    }
}
