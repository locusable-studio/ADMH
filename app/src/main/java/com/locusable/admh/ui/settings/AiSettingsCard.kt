package com.locusable.admh.ui.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.locusable.admh.R
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText

internal fun editableAiBaseUrl(value: String, profile: AiProfile): String {
    val endpoint = "/${profile.endpointPath}"
    val trimmed = value.trimEnd('/')
    return if (trimmed.endsWith(endpoint)) trimmed.removeSuffix(endpoint) else value
}

internal fun aiUrlWithSuffix(baseUrl: String, profile: AiProfile): String =
    editableAiBaseUrl(baseUrl.trim(), profile).trimEnd('/') + "/${profile.endpointPath}"

@Composable
internal fun AiSettingsCard(profile: AiProfile = AiProfile.GENERAL, continueLabel: String? = null, onContinue: (() -> Unit)? = null, showAction: Boolean = true) {
    val editor = rememberAiSettingsEditor(profile)
    val focus = LocalFocusManager.current
    val enabled = !editor.loading && editor.action == null
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {

        if (profile == AiProfile.GENERAL) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { editor.edit(url = "https://api.deepseek.com") },
                    label = { Text("DeepSeek") }, enabled = enabled)
                AssistChip(onClick = { editor.edit(url = "https://api.openai.com/v1") },
                    label = { Text("OpenAI") }, enabled = enabled)
            }
        }
        com.locusable.admh.ui.components.AppTextField(value = editor.baseUrl, onValueChange = { editor.edit(url = it) },
            label = { Text(appText(R.string.base_url)) }, singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            suffix = { Text("/${profile.endpointPath}") }, modifier = Modifier.fillMaxWidth())
        com.locusable.admh.ui.components.AppTextField(value = editor.model, onValueChange = { editor.edit(name = it) },
            label = { Text(appText(R.string.model_name)) }, singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
        com.locusable.admh.ui.components.AppTextField(value = editor.apiKey, onValueChange = { editor.edit(key = it) },
            label = { Text(appText(R.string.api_key)) }, singleLine = true, enabled = enabled,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth())
        if (profile == AiProfile.GENERAL && AiConfig(editor.baseUrl).supportsThinking) {
            ListItem(modifier = Modifier.clip(com.locusable.admh.ui.components.AppShapes.container),
                headlineContent = { Text(appText(R.string.ai_thinking)) },
                supportingContent = { com.locusable.admh.ui.components.AppSupportingText(appText(R.string.ai_thinking_hint)) },
                trailingContent = {
                    Switch(checked = editor.thinkingEnabled,
                        onCheckedChange = { editor.edit(thinking = it) }, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = appText(R.string.ai_thinking) })
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface))
        }
        if (editor.failed && editor.action == null && editor.message != null) {
            Surface(shape = com.locusable.admh.ui.components.AppShapes.container, color = MaterialTheme.colorScheme.errorContainer) {
                Text(com.locusable.admh.localizedMessage(checkNotNull(editor.message)), Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
            }
        } else if (editor.verified) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                com.locusable.admh.ui.common.AppIcon(R.drawable.ic_granted)
                Text(appText(R.string.verified), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
            }
        }
        if (showAction) AiSettingsAction(profile, continueLabel, onContinue)

    }
}

@Composable
private fun rememberAiSettingsEditor(profile: AiProfile): AiSettingsViewModel {
    val activity = LocalActivity.current as ComponentActivity
    return remember(activity, profile) {
        ViewModelProvider(activity)["ai-editor-${profile.name}", AiSettingsViewModel::class.java].also { it.initialize(profile) }
    }
}

@Composable
internal fun AiSettingsAction(profile: AiProfile = AiProfile.GENERAL, continueLabel: String? = null, onContinue: (() -> Unit)? = null) {
    val editor = rememberAiSettingsEditor(profile)
    val focus = LocalFocusManager.current
    val enabled = !editor.loading && editor.action == null
    val complete = editor.baseUrl.isNotBlank() && editor.model.isNotBlank() && editor.apiKey.isNotBlank()
    val continueReady = editor.verified && onContinue != null
    Button(onClick = {
        focus.clearFocus()
        if (continueReady) onContinue?.invoke() else editor.verify()
    }, enabled = enabled && complete, shape = com.locusable.admh.ui.components.AppShapes.container, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        if (editor.action != null) {
            CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(if (editor.loading) appText(R.string.loading_config) else editor.action ?: if (continueReady) continueLabel ?: appText(R.string.continue_action) else appText(R.string.verify))
    }
}
