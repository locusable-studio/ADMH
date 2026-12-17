package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import com.locusable.admh.ui.components.rowClick
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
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
private val groupShape = RoundedCornerShape(16.dp)
private val itemShape = RoundedCornerShape(4.dp)
private val itemSpacing = Arrangement.spacedBy(4.dp)

@Composable
internal fun settingsItemShape(): Shape = if (LocalInSettingsGroup.current) itemShape else AppShapes.container

@Composable
internal fun Modifier.settingsItemBackground(shape: Shape): Modifier =
    if (LocalInSettingsGroup.current) background(settingsContainerColor(), shape) else this

@Composable
internal fun SettingsRow(title: String, subtitle: String? = null, icon: Int? = null, enabled: Boolean = true,
    titleColor: Color = Color.Unspecified, shape: Shape? = null, maxLines: Int = Int.MAX_VALUE,
    navigates: Boolean = true, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val rowShape = shape ?: settingsItemShape()
    Box(Modifier.fillMaxWidth().settingsItemBackground(rowShape).rowClick(enabled = enabled, shape = rowShape) {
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
internal fun settingsItemInset() = if (LocalInSettingsGroup.current) 16.dp else 0.dp

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalInSettingsGroup provides true, LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.fillMaxWidth().clip(groupShape), verticalArrangement = itemSpacing, content = content)
    }
}

@Composable
internal fun ThemeModeSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val mode by ThemePreference.modeState(context).collectAsState()
    val haptics = LocalHapticFeedback.current
    val shape = settingsItemShape()
    val colors = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup(), verticalArrangement = itemSpacing) {
        ThemeMode.entries.forEach { option ->
            val selected = mode == option
            Surface(
                modifier = Modifier.fillMaxWidth().clip(shape).selectable(selected, role = Role.RadioButton) {
                    if (!selected) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        ThemePreference.setMode(context, option)
                    }
                },
                shape = shape,
                color = if (selected) colors.secondaryContainer else settingsContainerColor(),
                contentColor = if (selected) colors.onSecondaryContainer else colors.onSurface,
            ) {
                SettingsRowContent(
                    title = if (option == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(option.label),
                    subtitle = null, icon = null, maxLines = Int.MAX_VALUE,
                ) {
                    RadioButton(selected = selected, onClick = null,
                        colors = RadioButtonDefaults.colors(selectedColor = colors.onSecondaryContainer))
                }
            }
        }
    }
}
