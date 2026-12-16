package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import com.locusable.admh.ui.components.rowClick
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.locusable.admh.ui.components.AppShapes
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.ui.theme.ThemePreference

private val LocalInSettingsGroup = staticCompositionLocalOf { false }

@Composable
internal fun settingsItemShape(): Shape = if (LocalInSettingsGroup.current) AppShapes.control else AppShapes.container

@Composable
internal fun SettingsRow(title: String, subtitle: String? = null, icon: Int? = null, enabled: Boolean = true,
    titleColor: Color = Color.Unspecified, shape: Shape? = null, maxLines: Int = Int.MAX_VALUE,
    navigates: Boolean = true, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Box(Modifier.fillMaxWidth().rowClick(enabled = enabled, shape = shape ?: settingsItemShape(), onLongClick = onLongClick) {
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
    }) {
        SettingsRowContent(title, subtitle, icon, if(enabled) titleColor else MaterialTheme.colorScheme.onSurfaceVariant, maxLines,
            trailing = if (enabled && navigates) ({ SettingsChevron() }) else null)
    }
}

@Composable
private fun SettingsRowContent(
    title: String,
    subtitle: String?,
    icon: Int?,
    titleColor: Color = Color.Unspecified,
    maxLines: Int,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = if (subtitle.isNullOrBlank()) 56.dp else 66.dp).padding(horizontal = settingsItemInset(), vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(13.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = titleColor, maxLines = maxLines,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle,Modifier.padding(top=2.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (trailing != null) {
            Spacer(Modifier.width(12.dp))
            trailing()
        }
    }
}

@Composable
internal fun settingsItemInset() = if (LocalInSettingsGroup.current) 12.dp else 0.dp

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalInSettingsGroup provides true) {
        Surface(Modifier.fillMaxWidth(), shape = AppShapes.container, color = settingsContainerColor(),
            contentColor = MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.padding(4.dp), content = content)
        }
    }
}

@Composable
internal fun ThemeModeSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val mode by ThemePreference.modeState(context).collectAsState()
    ThemeMode.entries.forEach { option ->
        SettingsRow(if(option==ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(option.label),
            icon=if(mode==option) R.drawable.ic_circle_check else R.drawable.ic_circle, navigates = false) {
            ThemePreference.setMode(context,option)
        }
    }
}
