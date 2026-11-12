package com.locusable.cuip.ui.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.locusable.cuip.R
import com.locusable.cuip.ai.AiConfig
import com.locusable.cuip.ai.AiProfile
import com.locusable.cuip.appText

internal fun editableAiBaseUrl(value: String, profile: AiProfile): String {
    val endpoint = "/${profile.endpointPath}"
    val trimmed = value.trimEnd('/')
    return if (trimmed.endsWith(endpoint)) trimmed.removeSuffix(endpoint) else value
}

internal fun aiUrlWithSuffix(baseUrl: String, profile: AiProfile): String =
    editableAiBaseUrl(baseUrl.trim(), profile).trimEnd('/') + "/${profile.endpointPath}"

@Composable
internal fun AiSettingsCard(profile: AiProfile = AiProfile.GENERAL, continueLabel: String? = null, onContinue: (() -> Unit)? = null) {
    val activity = LocalActivity.current as ComponentActivity
    val editor = remember(activity, profile) {
        ViewModelProvider(activity)["ai-editor-${profile.name}", AiSettingsViewModel::class.java].also { it.initialize(profile) }
    }
    val focus = LocalFocusManager.current
    val enabled = !editor.loading && editor.action == null
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = MaterialTheme.colorScheme.surface,
        unfocusedContainerColor = MaterialTheme.colorScheme.surface,
        disabledContainerColor = MaterialTheme.colorScheme.surface,
        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant)
    val complete = editor.baseUrl.isNotBlank() && editor.model.isNotBlank() && editor.apiKey.isNotBlank()
    val continueReady = editor.verified && onContinue != null
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {

        if (profile == AiProfile.GENERAL) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { editor.edit(url = "https://api.deepseek.com") },
                    label = { Text("DeepSeek") }, enabled = enabled)
                AssistChip(onClick = { editor.edit(url = "https://api.openai.com/v1") },
                    label = { Text("OpenAI") }, enabled = enabled)
            }
        }
        OutlinedTextField(value = editor.baseUrl, onValueChange = { editor.edit(url = it) },
            label = { Text(appText(R.string.base_url)) }, singleLine = true, enabled = enabled,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            suffix = { Text("/${profile.endpointPath}") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = editor.model, onValueChange = { editor.edit(name = it) },
            label = { Text(appText(R.string.model_name)) }, singleLine = true, enabled = enabled,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = fieldColors,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = editor.apiKey, onValueChange = { editor.edit(key = it) },
            label = { Text(appText(R.string.api_key)) }, singleLine = true, enabled = enabled,
            shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
            colors = fieldColors,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth())
        if (profile == AiProfile.GENERAL && AiConfig(editor.baseUrl).supportsThinking) {
            ListItem(
                headlineContent = { Text(appText(R.string.ai_thinking)) },
                supportingContent = { Text(appText(R.string.ai_thinking_hint)) },
                trailingContent = {
                    Switch(checked = editor.thinkingEnabled,
                        onCheckedChange = { editor.edit(thinking = it) }, enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = appText(R.string.ai_thinking) })
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface))
        }
        val status = editor.action ?: editor.message ?: if (editor.verified) appText(R.string.verified) else appText(R.string.unverified)
        Surface(shape = MaterialTheme.shapes.medium,
            color = if (editor.failed && editor.action == null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh) {
            Text(com.locusable.cuip.localizedMessage(status), Modifier.fillMaxWidth().padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyMedium,
                color = if (editor.failed && editor.action == null) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface)
        }
        Button(onClick = {
            focus.clearFocus()
            if (continueReady) onContinue?.invoke() else editor.verify()
        }, enabled = enabled && complete, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            if (editor.action != null) {
                CircularProgressIndicator(Modifier.size(18.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(if (editor.loading) appText(R.string.loading_config) else editor.action ?: if (continueReady) continueLabel ?: appText(R.string.continue_action) else appText(R.string.verify))
        }

    }
}
