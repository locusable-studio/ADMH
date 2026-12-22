package com.locusable.admh.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.admh.R

@Composable
internal fun Modifier.choiceFeedback(
    selected: Boolean, enabled: Boolean, role: Role = Role.RadioButton, onSelect: () -> Unit,
): Modifier {
    val haptics = LocalHapticFeedback.current
    return clip(RoundedCornerShape(12.dp))
        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
        .selectable(selected, enabled = enabled, role = role) {
            if (!selected) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onSelect()
        }
}

@Composable
internal fun AppChoiceRow(
    label: String, selected: Boolean, icon: Int? = null, description: String? = null, onSelect: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().choiceFeedback(selected, true, onSelect = onSelect)
        .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp),
            tint = if (selected) colors.onPrimaryContainer else colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface)
            if (!description.isNullOrBlank()) Text(description, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall,
                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
        if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = colors.onPrimaryContainer)
    }
}

@Composable
internal fun AppSectionTabs(
    labels: List<String>, selectedIndex: Int, enabled: Boolean = true,
    preview: (@Composable (Int) -> Unit)? = null, overflow: (@Composable BoxWithConstraintsScope.(Modifier) -> Unit)? = null,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = AppShapes.container, color = colors.surfaceContainerLow) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inset = 4.dp
            val content = Modifier.padding(inset)
            val minWidth = (if (labels.size > 3) 56.dp else 76.dp) * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val available = maxWidth - inset * 2
            val singleLine = overflow != null
            val tabWidth = if (singleLine && labels.size <= 3) {
                val measurer = rememberTextMeasurer()
                val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                val widest = remember(labels, measurer, style) {
                    labels.maxOfOrNull { measurer.measure(it, style, softWrap = false).size.width } ?: 0
                }
                maxOf(minWidth, with(LocalDensity.current) { widest.toDp() } + 16.dp)
            } else minWidth
            val scrollable = available < tabWidth * labels.size + 4.dp * (labels.size - 1)
            if (overflow != null && (labels.size > 3 || scrollable)) {
                overflow(content)
                return@BoxWithConstraints
            }
            val selectedTab = remember { BringIntoViewRequester() }
            if (scrollable) LaunchedEffect(selectedIndex, available, labels, tabWidth) {
                selectedTab.bringIntoView()
            }
            val layout = if (scrollable) content.horizontalScroll(rememberScrollState()) else content.fillMaxWidth()
            Row(layout.selectableGroup().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                labels.forEachIndexed { index, label ->
                    val selected = index == selectedIndex
                    val width = if (scrollable) Modifier.widthIn(min = minWidth) else Modifier.weight(1f)
                    Column(width.fillMaxHeight().heightIn(min = 48.dp)
                        .then(if (scrollable && selected) Modifier.bringIntoViewRequester(selectedTab) else Modifier)
                        .choiceFeedback(selected, enabled, if (preview == null) Role.Tab else Role.RadioButton) {
                            if (!selected) onSelect(index)
                        }.padding(horizontal = if (singleLine) 8.dp else 4.dp, vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                        preview?.invoke(index)
                        Text(label, style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                            textAlign = TextAlign.Center, maxLines = if (singleLine) 1 else Int.MAX_VALUE,
                            overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip)
                    }
                }
            }
        }
    }
}
