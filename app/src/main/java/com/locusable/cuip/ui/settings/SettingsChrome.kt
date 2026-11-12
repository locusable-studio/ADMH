package com.locusable.cuip.ui.settings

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.ui.theme.ThemeMode
import com.locusable.cuip.ui.theme.ThemePreference

@Composable
internal fun SettingsBottomBar(page: String?, detailTitle: String?, onBack: () -> Unit,
    permissionsNeedAction: Boolean = false, onSelect: (String?) -> Unit) {
    val haptics = LocalHapticFeedback.current
    Surface(modifier = Modifier.widthIn(max = 560.dp), shape = RoundedCornerShape(32.dp), color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary, shadowElevation = 6.dp) {
        if (detailTitle != null) {
            Row(Modifier.clickable(role = Role.Button, onClickLabel = appText(R.string.back)) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onBack()
            }.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_back), appText(R.string.back), tint = MaterialTheme.colorScheme.primary)
                }
                Text(settingLabel(detailTitle), Modifier.weight(1f, fill = false).padding(end = 20.dp), fontWeight = FontWeight.Medium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        } else {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(Triple(null, appText(R.string.settings), R.drawable.ic_nav_settings), Triple("权限", "权限", R.drawable.ic_nav_permission),
                    Triple("关于", "关于", R.drawable.ic_nav_profile)).forEach { (destination, title, icon) ->
                    val selected = page == destination
                    val needsPermission = destination == "权限" && permissionsNeedAction
                    val easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
                    val fill by animateColorAsState(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent, tween(350, easing = easing), label = "tabFill")
                    val foreground by animateColorAsState(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface, tween(350, easing = easing), label = "tabForeground")
                    Row(Modifier.clip(RoundedCornerShape(24.dp)).background(fill)
                        .selectable(selected, role = Role.Tab, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(destination)
                        }).semantics {
                            if (needsPermission) stateDescription = appText(R.string.settings_permissions_need_action)
                        }.padding(horizontal = if (selected) 18.dp else 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BadgedBox(badge = {
                            if (needsPermission) SettingsAttentionDot(foreground)
                        }) {
                            Icon(painterResource(icon), settingLabel(title), Modifier.size(24.dp), tint = foreground)
                        }
                        AnimatedVisibility(selected,
                            enter = fadeIn(tween(300, easing = easing)) + expandHorizontally(tween(350, easing = easing)),
                            exit = fadeOut(tween(150, easing = easing)) + shrinkHorizontally(tween(250, easing = easing))) {
                            Text(settingLabel(title), color = foreground, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PermissionStatusCard(icon: Int, title: String, description: String, granted: Boolean, onClick: () -> Unit) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(settingLabel(title), style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            if (granted) Icon(painterResource(R.drawable.ic_granted), appText(R.string.allowed), Modifier.size(28.dp), tint = MaterialTheme.colorScheme.primary)
            else TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 8.dp)) { Text(appText(R.string.grant), maxLines = 1) }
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
                Text(settingLabel(title), style = MaterialTheme.typography.titleMedium)
                if (!subtitle.isNullOrBlank()) Text(settingLabel(subtitle), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            SettingsChevron()
        }
    }
}

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    MaterialTheme(shapes = MaterialTheme.shapes.copy(medium = RoundedCornerShape(4.dp))) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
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
                                    .selectable(mode == option, role = Role.RadioButton,
                                        onClick = { ThemePreference.setMode(context, option) })
                                    .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = mode == option, onClick = null)
                                    Spacer(Modifier.width(8.dp))
                                    Text(if (option == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(option.label), Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    } else {
                    val width = (maxWidth - 8.dp) / 3

                    val position by animateFloatAsState(mode.ordinal.toFloat(), spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessMediumLow), label = "themeSelection")
                    Box(Modifier.offset(x = (width + 4.dp) * position).width(width).height(40.dp).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.primary))
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ThemeMode.entries.forEach { option ->
                            val foreground by animateColorAsState(
                                if (mode == option) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                spring(stiffness = Spring.StiffnessMedium), label = "themeText")
                            Box(Modifier.weight(1f).height(40.dp).selectable(mode == option, role = Role.RadioButton, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
                                onClick = { ThemePreference.setMode(context, option) }), contentAlignment = Alignment.Center) {
                                Text(if (option == ThemeMode.SYSTEM) appText(R.string.system_theme) else settingLabel(option.label), fontWeight = FontWeight.Medium,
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
