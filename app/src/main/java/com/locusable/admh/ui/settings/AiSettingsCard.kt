package com.locusable.admh.ui.settings

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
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
internal fun AiProviderField(
    provider: AiProvider, baseUrl: String, endpointPath: String, enabled: Boolean,
    onEdit: (String) -> Unit, onSelect: (AiProvider) -> Unit,
) {
    val focus = LocalFocusManager.current
    val label = appText(R.string.ai_base_url)
    var expanded by remember(enabled, provider) { mutableStateOf(false) }
    fun chooseProvider() {
        focus.clearFocus()
        expanded = true
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (provider == AiProvider.CUSTOM) {
            val suffix = "/$endpointPath"
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AppTextField(value = baseUrl, onValueChange = onEdit,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
                    enabled = enabled, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                    trailingIcon = {
                        IconButton(::chooseProvider, enabled = enabled) { AppDropdownArrow(expanded, label, 20.dp) }
                    })
                AppSupportingText(appText(R.string.ai_endpoint_path, suffix), Modifier.padding(start = 12.dp))
            }
        } else {
            val colors = MaterialTheme.colorScheme
            Surface(shape = AppShapes.control,
                color = settingsContainerColor(), contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(1.dp, if (expanded) colors.primary else colors.outlineVariant)) {
                Row(Modifier.fillMaxWidth().rowClick(enabled = enabled, shape = AppShapes.control, role = Role.Button, onClick = ::chooseProvider)
                    .heightIn(min = 56.dp).padding(start = 16.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(requireNotNull(provider.label), style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium, color = if (enabled) colors.onSurface else colors.onSurfaceVariant)
                        Text(baseUrl, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { AppDropdownArrow(expanded, label, 20.dp) }
                }
            }
        }
        if (expanded) AppChoiceDropdown(maxWidth, provider.ordinal, { expanded = false }) {
            items(AiProvider.entries) { option ->
                AppChoiceRow(option.label ?: appText(R.string.ai_custom_provider), option == provider,
                    description = option.baseUrl) {
                    expanded = false
                    if (option != provider) onSelect(option)
                }
            }
        }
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
        AppFieldLabel(appText(R.string.ai_base_url), fieldLabel)
        AiProviderField(editor.provider, editor.baseUrl, profile.endpointPath, enabled,
            onEdit = { editor.edit(url = it) }, onSelect = editor::selectProvider)
        AppFieldLabel(appText(R.string.model_name), fieldLabel)
        AppTextField(value = editor.model, onValueChange = { editor.edit(name = it) },
            singleLine = true, enabled = enabled,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = appText(R.string.model_name) })
        AppFieldLabel(appText(R.string.api_key), fieldLabel)
        AppTextField(value = editor.apiKey, onValueChange = { editor.edit(key = it) },
            singleLine = true, enabled = enabled, visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = appText(R.string.api_key) })
        FlowRow(Modifier.padding(top = 8.dp), itemVerticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { focus.clearFocus(); editor.verify() }, enabled = enabled && complete, elevation = null,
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
