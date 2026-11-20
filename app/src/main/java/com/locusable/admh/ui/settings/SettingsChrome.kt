package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.ui.theme.ThemePreference

@Composable
internal fun PermissionStatusCard(icon: Int, title: String, description: String, granted: Boolean?, required: Boolean = false, actionLabel: String = appText(R.string.grant), onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(appText(if (required) R.string.permission_required else R.string.permission_optional),
                        style = MaterialTheme.typography.labelSmall, color = if (required && granted != true) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                com.locusable.admh.ui.components.AppSupportingText(description)
            }
            Spacer(Modifier.width(12.dp))
            if (granted == true) Icon(painterResource(R.drawable.ic_granted), appText(R.string.allowed), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            else TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(actionLabel, maxLines = 1) }
        }
    }
}

@Composable
internal fun SettingsRow(title: String, subtitle: String? = null, icon: Int? = null, enabled: Boolean = true, titleColor: Color = Color.Unspecified, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Card(onClick = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() }, enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp),
        colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
        SettingsRowContent(title, subtitle, icon, titleColor) { SettingsChevron() }
    }
}

@Composable
internal fun SettingsInfoRow(title: String, subtitle: String, icon: Int) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp),
        colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
        SettingsRowContent(title, subtitle, icon)
    }
}

@Composable
private fun SettingsRowContent(
    title: String,
    subtitle: String?,
    icon: Int?,
    titleColor: Color = Color.Unspecified,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = titleColor)
            if (!subtitle.isNullOrBlank()) com.locusable.admh.ui.components.AppSupportingText(subtitle)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    MaterialTheme(shapes = MaterialTheme.shapes.copy(medium = RoundedCornerShape(4.dp))) {
        Column(Modifier.fillMaxWidth().clip(com.locusable.admh.ui.components.AppShapes.container), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
    }
}

@Composable
internal fun ThemeModeCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val mode by ThemePreference.modeState(context).collectAsState()
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), colors = CardDefaults.cardColors(containerColor = settingsContainerColor())) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appText(R.string.theme_mode), style = MaterialTheme.typography.labelLarge)
            com.locusable.admh.ui.components.AppSingleChoice(
                labels = ThemeMode.entries.map { if (it == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(it.label) },
                selectedIndex = mode.ordinal,
                onSelect = { ThemePreference.setMode(context, ThemeMode.entries[it]) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
