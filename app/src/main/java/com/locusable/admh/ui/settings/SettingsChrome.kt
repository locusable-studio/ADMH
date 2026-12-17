package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import com.locusable.admh.ui.components.rowClick
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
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
private val itemShape = RectangleShape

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
    Box(Modifier.fillMaxWidth().settingsItemBackground(rowShape).rowClick(enabled = enabled, shape = if (rowShape == RectangleShape) AppShapes.control else rowShape) {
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
        Column(Modifier.fillMaxWidth().clip(groupShape)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
            verticalArrangement = Arrangement.spacedBy(1.dp), content = content)
    }
}

@Composable
internal fun ThemeModeSetting() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val mode by ThemePreference.modeState(context).collectAsState()
    com.locusable.admh.ui.components.AppSectionTabs(
        labels = ThemeMode.entries.map { if (it == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(it.label) },
        selectedIndex = mode.ordinal,
        preview = { ThemeModePreview(ThemeMode.entries[it]) },
    ) { ThemePreference.setMode(context, ThemeMode.entries[it]) }
}

@Composable
private fun ThemeModePreview(mode: ThemeMode) {
    val light = Color(0xFFF4F1F7)
    val dark = Color(0xFF2B2930)
    val shape = RoundedCornerShape(6.dp)
    Box(Modifier.size(38.dp, 25.dp).clip(shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)) {
        when (mode) {
            ThemeMode.SYSTEM -> Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight().background(light))
                Box(Modifier.weight(1f).fillMaxHeight().background(dark))
            }
            ThemeMode.LIGHT -> Box(Modifier.fillMaxSize().background(light))
            ThemeMode.DARK -> Box(Modifier.fillMaxSize().background(dark))
        }
    }
}
