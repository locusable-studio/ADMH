package com.locusable.cuip

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.locusable.cuip.speech.SavedRecording

internal data class CapsuleColorFilter(val index: Int)
internal fun capsuleColorFilter(record: SavedRecording) = CapsuleColorFilter(record.colorIndex)

@Composable
internal fun CapsuleToolbar(
    colors: List<CapsuleColorFilter>, selected: CapsuleColorFilter?, showFilters: Boolean,
    allExpanded: Boolean, enabled: Boolean, onToggleFilters: () -> Unit,
    onFilter: (CapsuleColorFilter?) -> Unit, onToggleExpanded: () -> Unit, onArchiveAll: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    settingsEnabled: Boolean = enabled,
    settingsNeedsAction: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurfaceVariant
    val shape = RoundedCornerShape(16.dp)

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(shape = shape, color = scheme.surfaceContainerHigh, contentColor = ink, shadowElevation = 2.dp) {
            Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (colors.isNotEmpty()) {
                    IconToggleButton(
                        checked = showFilters || selected != null,
                        onCheckedChange = { onToggleFilters() },
                        enabled = enabled,
                        colors = IconButtonDefaults.iconToggleButtonColors(
                            contentColor = ink,
                            checkedContainerColor = scheme.secondaryContainer,
                            checkedContentColor = scheme.onSecondaryContainer
                        )
                    ) {
                        Icon(painterResource(R.drawable.ic_color_filter), appText(R.string.filter_color), Modifier.size(20.dp))
                    }
                    IconButton(onClick = onToggleExpanded, enabled = enabled, colors = IconButtonDefaults.iconButtonColors(contentColor = ink)) {
                        Icon(painterResource(if (allExpanded) R.drawable.ic_collapse_all else R.drawable.ic_expand_all),
                            appText(if (allExpanded) R.string.collapse_all else R.string.expand_all), Modifier.size(20.dp))
                    }
                    IconButton(onClick = onArchiveAll, enabled = enabled, colors = IconButtonDefaults.iconButtonColors(contentColor = ink)) {
                        Icon(painterResource(R.drawable.ic_archive), appText(R.string.archive_all), Modifier.size(20.dp))
                    }
                }
                if (onOpenSettings != null) {
                    IconButton(onClick = onOpenSettings, enabled = settingsEnabled,
                        modifier = Modifier.semantics {
                            if (settingsNeedsAction) stateDescription = appText(R.string.settings_needs_action)
                        },
                        colors = IconButtonDefaults.iconButtonColors(contentColor = ink)) {
                        BadgedBox(badge = {
                            if (settingsNeedsAction) SettingsAttentionDot(scheme.primary)
                        }) {
                            Icon(painterResource(R.drawable.ic_settings), appText(R.string.settings), Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        if (showFilters && colors.isNotEmpty()) {
            Surface(shape = shape, color = scheme.surfaceContainerHigh, contentColor = ink, shadowElevation = 2.dp) {
                Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(48.dp).clip(CircleShape)
                        .selectable(selected == null, enabled = enabled, role = Role.RadioButton, onClick = { onFilter(null) })
                        .semantics { contentDescription = appText(R.string.all_colors) }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(20.dp)
                            .background(Brush.sweepGradient(listOf(
                                Color(0xFFF3A6B5), Color(0xFFF3C38E), Color(0xFFF0DF8B),
                                Color(0xFFB4D6A3), Color(0xFF9AD8CF), Color(0xFFA8C6F0),
                                Color(0xFFCAB2E8), Color(0xFFF3A6B5)
                            )), CircleShape)
                            .border(if (selected == null) 2.dp else 1.dp,
                                ink.copy(alpha = if (selected == null) 1f else 0.3f), CircleShape),
                            contentAlignment = Alignment.Center) {
                            if (selected == null) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = Color(0xFF241F23))
                        }
                    }
                    colors.forEach { color ->
                        val label = recordColorNames[color.index - 1]
                        val foreground = customRecordForeground(color.index)
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .selectable(selected == color, enabled = enabled, role = Role.RadioButton, onClick = { onFilter(color) })
                            .semantics { contentDescription = appText(R.string.filter_named_color, settingLabel(label)) }, contentAlignment = Alignment.Center) {
                            Box(Modifier.size(20.dp).background(customRecordColor(color.index), CircleShape)
                                .border(if (selected == color) 2.dp else 1.dp, foreground.copy(alpha = if (selected == color) 1f else 0.3f), CircleShape), contentAlignment = Alignment.Center) {
                                if (selected == color) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = foreground)
                            }
                        }
                    }
                }
            }
        }
    }
}
