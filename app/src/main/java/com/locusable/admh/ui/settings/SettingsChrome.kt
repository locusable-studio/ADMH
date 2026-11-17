package com.locusable.admh.ui.settings

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.ui.theme.ThemePreference

@Composable
internal fun SettingsBottomBack(title: String, onBack: () -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), contentAlignment = Alignment.Center) {
        SettingsBackPill(title, onBack)
    }
}

@Composable
internal fun SettingsBackPill(title: String, onBack: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Surface(shape = RoundedCornerShape(32.dp), color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary, shadowElevation = 6.dp) {
        Row(Modifier.clickable(role = Role.Button, onClickLabel = appText(R.string.back)) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onBack()
        }.semantics { contentDescription = appText(R.string.back) }.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_back), null, tint = MaterialTheme.colorScheme.primary)
            }
            Text(title, Modifier.weight(1f, fill = false).padding(end = 20.dp), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun PermissionStatusCard(icon: Int, title: String, description: String, granted: Boolean?, actionLabel: String = appText(R.string.grant), onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                com.locusable.admh.ui.components.AppSupportingText(description)
            }
            Spacer(Modifier.width(12.dp))
            if (granted == true) Icon(painterResource(R.drawable.ic_granted), appText(R.string.allowed), Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            else TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(actionLabel, maxLines = 1) }
        }
    }
}

@Composable
internal fun SettingsRow(title: String, subtitle: String? = null, icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    Card(onClick = { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); onClick() }, enabled = enabled, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(20.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (!subtitle.isNullOrBlank()) com.locusable.admh.ui.components.AppSupportingText(subtitle)
            }
            Spacer(Modifier.width(12.dp))
            SettingsChevron()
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
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(appText(R.string.theme_mode), style = MaterialTheme.typography.labelLarge)
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                BoxWithConstraints(Modifier.padding(4.dp)) {
                    val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                    if (maxWidth < (270 * fontScale).dp) {
                        Column(Modifier.fillMaxWidth()) {
                            ThemeMode.entries.forEach { option ->
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .clip(com.locusable.admh.ui.components.AppShapes.container)
                                    .selectable(mode == option, role = Role.RadioButton,
                                        onClick = { ThemePreference.setMode(context, option) })
                                    .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = mode == option, onClick = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (option == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(option.label), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    } else {
                    val width = (maxWidth - 8.dp) / 3

                    val position by animateFloatAsState(mode.ordinal.toFloat(), spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow), label = "themeSelection")
                    Box(Modifier.offset(x = (width + 4.dp) * position).width(width).height(48.dp).clip(com.locusable.admh.ui.components.AppShapes.container).background(MaterialTheme.colorScheme.primary))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ThemeMode.entries.forEach { option ->
                            val foreground by animateColorAsState(
                                if (mode == option) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                spring(stiffness = Spring.StiffnessMedium), label = "themeText")
                            Box(Modifier.weight(1f).height(48.dp).selectable(mode == option, role = Role.RadioButton, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
                                onClick = { ThemePreference.setMode(context, option) }), contentAlignment = Alignment.Center) {
                                Text(if (option == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(option.label), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                                    color = foreground, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        }
                    }
                    }
                }
            }
        }
    }
}
