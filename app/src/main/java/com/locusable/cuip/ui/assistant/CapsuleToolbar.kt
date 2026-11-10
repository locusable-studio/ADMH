package com.locusable.cuip.ui.assistant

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
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.cards.customRecordColor
import com.locusable.cuip.ui.cards.customRecordForeground
import com.locusable.cuip.ui.cards.recordColorNames
import com.locusable.cuip.ui.settings.SettingsAttentionDot
import com.locusable.cuip.ui.settings.settingLabel

internal data class CapsuleColorFilter(val index: Int)
internal fun capsuleColorFilter(record: CardRecord) = CapsuleColorFilter(record.colorIndex)

internal enum class CapsuleTypeFilter(val category: String, val icon: Int, val label: Int) {
    ITEM("item", R.drawable.ic_inventory, R.string.item),
    TODO("todo", R.drawable.ic_reminder, R.string.todo),
    LEDGER("ledger", R.drawable.ic_ledger, R.string.ledger),
    MEASUREMENT("measurement", R.drawable.ic_measurement, R.string.filter_measurement),
    NOTE("note", R.drawable.ic_note, R.string.note),
}

internal fun capsuleTypeFilter(record: CardRecord) =
    CapsuleTypeFilter.entries.firstOrNull { it.category == record.category } ?: CapsuleTypeFilter.NOTE

@Composable
internal fun CapsuleToolbar(
    colors: List<CapsuleColorFilter>, selected: CapsuleColorFilter?, showFilters: Boolean,
    allExpanded: Boolean, enabled: Boolean, onToggleFilters: () -> Unit,
    onFilter: (CapsuleColorFilter?) -> Unit, onToggleExpanded: () -> Unit,
    onOpenSettings: (() -> Unit)? = null,
    settingsEnabled: Boolean = enabled,
    settingsNeedsAction: Boolean = false,
    types: List<CapsuleTypeFilter> = emptyList(),
    selectedType: CapsuleTypeFilter? = null,
    onTypeFilter: (CapsuleTypeFilter?) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurfaceVariant
    val shape = RoundedCornerShape(16.dp)

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(shape = shape, color = scheme.surfaceContainerHigh, contentColor = ink, shadowElevation = 2.dp) {
            Row(Modifier.padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (colors.isNotEmpty()) {
                    IconToggleButton(
                        checked = showFilters || selected != null || selectedType != null,
                        onCheckedChange = { onToggleFilters() },
                        enabled = enabled,
                        colors = IconButtonDefaults.iconToggleButtonColors(
                            contentColor = ink,
                            checkedContainerColor = scheme.secondaryContainer,
                            checkedContentColor = scheme.onSecondaryContainer
                        )
                    ) {
                        Icon(painterResource(R.drawable.ic_color_filter), appText(R.string.filter_cards), Modifier.size(20.dp))
                    }
                    IconButton(onClick = onToggleExpanded, enabled = enabled, colors = IconButtonDefaults.iconButtonColors(contentColor = ink)) {
                        Icon(painterResource(if (allExpanded) R.drawable.ic_collapse_all else R.drawable.ic_expand_all),
                            appText(if (allExpanded) R.string.collapse_all else R.string.expand_all), Modifier.size(20.dp))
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
                Column {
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
                    if (types.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            (listOf<CapsuleTypeFilter?>(null) + types).forEach { type ->
                                val active = selectedType == type
                                Box(Modifier.size(48.dp).clip(CircleShape)
                                    .selectable(active, enabled = enabled, role = Role.RadioButton,
                                        onClick = { onTypeFilter(type) })
                                    .semantics { contentDescription = if (type == null) appText(R.string.all_card_types)
                                        else appText(R.string.filter_card_type, appText(type.label)) },
                                    contentAlignment = Alignment.Center) {
                                    Box(Modifier.size(32.dp).background(
                                        if (active) scheme.secondaryContainer else Color.Transparent, CircleShape),
                                        contentAlignment = Alignment.Center) {
                                        Icon(painterResource(type?.icon ?: R.drawable.ic_all_types), null,
                                            Modifier.size(20.dp), tint = if (active) scheme.onSecondaryContainer else ink)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
