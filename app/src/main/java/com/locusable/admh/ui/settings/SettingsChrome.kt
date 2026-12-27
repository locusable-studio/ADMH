package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.AppIconTile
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
internal fun settingsItemShape(): Shape = if (LocalInSettingsGroup.current) RectangleShape else AppShapes.container

@Composable
internal fun SettingsDivider(afterIcon: Boolean = false) {
    HorizontalDivider(Modifier.padding(start = if (afterIcon) 62.dp else groupInset, end = groupInset),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .65f))
}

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
            SettingsLabel(title, Modifier.padding(start = 4.dp, top = 6.dp, bottom = 8.dp))
        }
        CompositionLocalProvider(LocalInSettingsGroup provides true, LocalContentColor provides colors.onSurface) {
            Column(Modifier.fillMaxWidth().clip(shape).background(settingsContainerColor())
                .border(1.dp, colors.outlineVariant.copy(alpha = .54f), shape), content = content)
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
        trailing = if (navigates) ({ if (enabled) SettingsChevron() else Spacer(Modifier.size(16.dp)) }) else null,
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
        val colors = MaterialTheme.colorScheme
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.scale(.84f),
            colors = SwitchDefaults.colors(uncheckedTrackColor = colors.surfaceContainerHighest,
                uncheckedBorderColor = colors.outlineVariant, uncheckedThumbColor = colors.onSurfaceVariant))
    }
}

@Composable
private fun SettingsRowContent(
    title: String, subtitle: String?, icon: Int?, titleColor: Color,
    modifier: Modifier, trailing: (@Composable () -> Unit)?,
) {
    val hasSubtitle = !subtitle.isNullOrBlank()
    Row(modifier.fillMaxWidth().heightIn(min = if (hasSubtitle) 68.dp else 56.dp)
        .padding(horizontal = if (LocalInSettingsGroup.current) groupInset else 0.dp, vertical = if (hasSubtitle) 12.dp else 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) AppIconTile(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = titleColor, fontWeight = FontWeight.Medium)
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
    val shape = RoundedCornerShape(8.dp)
    Canvas(Modifier.size(60.dp, 40.dp).clip(shape)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)) {
        fun preview(colors: ColorScheme) {
            drawRect(colors.surface)
            drawLine(colors.onSurface, Offset(9.dp.toPx(), 9.dp.toPx()), Offset(25.dp.toPx(), 9.dp.toPx()),
                3.dp.toPx(), StrokeCap.Round)
            for (y in listOf(20.dp.toPx(), 30.dp.toPx())) {
                drawCircle(colors.primary, 2.dp.toPx(), Offset(10.dp.toPx(), y))
                drawLine(colors.onSurfaceVariant.copy(alpha = .55f), Offset(18.dp.toPx(), y),
                    Offset(50.dp.toPx(), y), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        when (mode) {
            ThemeMode.LIGHT -> preview(AdmhLightColors)
            ThemeMode.DARK -> preview(AdmhDarkColors)
            ThemeMode.SYSTEM -> {
                preview(AdmhLightColors)
                clipRect(left = size.width / 2) { preview(AdmhDarkColors) }
            }
        }
    }
}
