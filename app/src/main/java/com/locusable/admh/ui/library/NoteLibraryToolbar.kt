package com.locusable.admh.ui.library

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
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.cards.customRecordColor
import com.locusable.admh.ui.cards.customRecordForeground
import com.locusable.admh.ui.cards.recordColorNames
import com.locusable.admh.ui.settings.settingLabel

internal data class NoteColorFilter(val index: Int)
internal fun noteColorFilter(record: CardRecord) = NoteColorFilter(com.locusable.admh.domain.card.resolvedRecordColor(record.colorIndex, record.category))

internal enum class NoteTypeFilter(val category: String, val icon: Int, val label: Int) {
    ITEM("item", R.drawable.ic_inventory, R.string.item),
    TODO("todo", R.drawable.ic_reminder, R.string.todo),
    LEDGER("ledger", R.drawable.ic_ledger, R.string.ledger),
    MEASUREMENT("measurement", R.drawable.ic_measurement, R.string.filter_measurement),
    NOTE("note", R.drawable.ic_note, R.string.note),
}

internal fun noteTypeFilter(record: CardRecord) =
    NoteTypeFilter.entries.firstOrNull { it.category == record.category } ?: NoteTypeFilter.NOTE

@Composable
internal fun NoteLibraryToolbar(
    colors: List<NoteColorFilter>, selected: NoteColorFilter?, showFilters: Boolean,
    enabled: Boolean, onToggleFilters: () -> Unit,
    onFilter: (NoteColorFilter?) -> Unit,
    types: List<NoteTypeFilter> = emptyList(),
    selectedType: NoteTypeFilter? = null,
    onTypeFilter: (NoteTypeFilter?) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val ink = scheme.onSurfaceVariant
    val shape = com.locusable.admh.ui.components.AppShapes.container

    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
        Box {
        Surface(shape = shape, color = scheme.surface, contentColor = ink, shadowElevation = 0.dp) {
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
                }
            }
        }
        DropdownMenu(expanded = showFilters && colors.isNotEmpty(),
            onDismissRequest = { if (showFilters) onToggleFilters() },
            modifier = Modifier.width(320.dp), shape = shape, containerColor = scheme.surface) {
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
                            (listOf<NoteTypeFilter?>(null) + types).forEach { type ->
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
