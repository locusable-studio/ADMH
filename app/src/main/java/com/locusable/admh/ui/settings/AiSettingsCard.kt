package com.locusable.admh.ui.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppSingleChoice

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
            AppSingleChoice(
                labels = listOf("OpenAI"),
                selectedIndex = if (editor.baseUrl.trim().trimEnd('/') == profile.defaultUrl) 0 else -1,
                onSelect = { editor.edit(url = profile.defaultUrl) },
                modifier = Modifier.fillMaxWidth(),
                enabled = enabled,
            )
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
        Box(Modifier.fillMaxWidth().heightIn(min = 24.dp), contentAlignment = Alignment.CenterStart) {
            Text(
                appText(R.string.model_config_failed),
                modifier = if (editor.failed) Modifier else Modifier.alpha(0f).semantics { hideFromAccessibility() },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            if (editor.verified && !editor.failed) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    com.locusable.admh.ui.common.AppIcon(R.drawable.ic_granted)
                    Text(appText(R.string.verified), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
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
