package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.rowClick
import com.locusable.admh.ui.components.rowFeedback
import com.locusable.admh.ui.theme.AdmhDarkColors
import com.locusable.admh.ui.theme.AdmhLightColors
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.ui.theme.ThemePreference

private val LocalInSettingsGroup = staticCompositionLocalOf { false }
private val groupInset = 16.dp

internal inline fun android.content.Context.saveSetting(action: () -> Unit) {
    try {
        action()
    } catch (failure: Exception) {
        if (failure is kotlinx.coroutines.CancellationException ||
            failure !is IllegalStateException && failure !is SecurityException && failure !is java.io.IOException) throw failure
        android.widget.Toast.makeText(this, appText(R.string.save_failed), android.widget.Toast.LENGTH_SHORT).show()
    }
}

@Composable
internal fun settingsItemShape(): Shape = if (LocalInSettingsGroup.current) AppShapes.control else AppShapes.container

@Composable
internal fun SettingsLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun SettingsGroup(
    title: String? = null, shape: Shape = AppShapes.floating, content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        if (title != null) {
            SettingsLabel(title, Modifier.padding(start = groupInset, top = 8.dp, bottom = 7.dp))
        }
        CompositionLocalProvider(LocalInSettingsGroup provides true, LocalContentColor provides colors.onSurface) {
            Column(Modifier.fillMaxWidth().clip(shape).background(settingsContainerColor()), content = content)
        }
    }
}

@Composable
internal fun SettingsRow(
    title: String, subtitle: String? = null, icon: Int? = null, enabled: Boolean = true,
    titleColor: Color = Color.Unspecified, navigates: Boolean = true, onClick: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    SettingsRowContent(
        title, subtitle, icon, if (enabled) titleColor else MaterialTheme.colorScheme.onSurfaceVariant,
        Modifier.rowClick(enabled = enabled, shape = settingsItemShape(), role = Role.Button) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onClick()
        },
        trailing = if (enabled && navigates) ({ SettingsChevron() }) else null,
    )
}

@Composable
internal fun OptionSwitch(
    title: String, description: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsRowContent(
        title, description, null, if (enabled) Color.Unspecified else MaterialTheme.colorScheme.onSurfaceVariant,
        Modifier.rowFeedback(source, settingsItemShape())
            .toggleable(value = checked, interactionSource = source, indication = null, enabled = enabled, role = Role.Switch) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                context.saveSetting { onChange(it) }
            },
    ) {
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.scale(0.83f))
    }
}

@Composable
private fun SettingsRowContent(
    title: String, subtitle: String?, icon: Int?, titleColor: Color,
    modifier: Modifier, trailing: (@Composable () -> Unit)?,
) {
    val hasSubtitle = !subtitle.isNullOrBlank()
    Row(modifier.fillMaxWidth().heightIn(min = if (hasSubtitle) 68.dp else 52.dp)
        .padding(horizontal = if (LocalInSettingsGroup.current) groupInset else 0.dp, vertical = if (hasSubtitle) 12.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Box(Modifier.size(32.dp).background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = .62f),
                RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = titleColor,
                fontWeight = if (hasSubtitle) FontWeight.Medium else FontWeight.Normal)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing?.invoke()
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
    ) { context.saveSetting { ThemePreference.setMode(context, ThemeMode.entries[it]) } }
}

@Composable
private fun ThemeModePreview(mode: ThemeMode) {
    val light = AdmhLightColors.surfaceContainerLow
    val dark = AdmhDarkColors.surfaceContainerLow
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
