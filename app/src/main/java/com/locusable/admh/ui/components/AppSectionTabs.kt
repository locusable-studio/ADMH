package com.locusable.admh.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.locusable.admh.R

@Composable
internal fun Modifier.choiceFeedback(
    selected: Boolean, enabled: Boolean, role: Role = Role.RadioButton,
    highlightSelection: Boolean = true, source: MutableInteractionSource = remember { MutableInteractionSource() },
    onSelect: () -> Unit,
): Modifier {
    val haptics = LocalHapticFeedback.current
    val shape = AppShapes.control
    return clip(shape)
        .background(if (selected && highlightSelection) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .66f) else Color.Transparent)
        .rowFeedback(source, shape, pressOpacity = if (highlightSelection) .055f else 0f)
        .selectable(selected, interactionSource = source, indication = null, enabled = enabled, role = role) {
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
                fontWeight = FontWeight.Medium,
                color = if (selected) colors.onPrimaryContainer else colors.onSurface)
            if (!description.isNullOrBlank()) Text(description, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall,
                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant)
        }
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            if (selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = colors.primary)
        }
    }
}

@Composable
internal fun AppFilterTabs(labels: List<String>, selectedIndex: Int, icons: List<Int> = emptyList(), onSelect: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    PrimaryTabRow(selectedTabIndex = selectedIndex, containerColor = colors.surface,
        indicator = { TabRowDefaults.PrimaryIndicator(Modifier.tabIndicatorOffset(selectedIndex), height = 3.dp) },
        divider = { HorizontalDivider(color = colors.outlineVariant.copy(alpha = .7f)) }) {
        labels.forEachIndexed { index, label ->
            AppTextTab(label, index == selectedIndex, icons.getOrNull(index)) { onSelect(index) }
        }
    }
}

@Composable
internal fun AppScrollableTabs(labels: List<String>, selectedIndex: Int, icons: List<Int> = emptyList(), onSelect: (Int) -> Unit) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Medium)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (labels.isEmpty()) return@BoxWithConstraints
        val slot = with(density) { (maxWidth / labels.size - 16.dp).roundToPx() }
        if (labels.size in 2..5 && labels.all { measurer.measure(it, style, softWrap = false).size.width <= slot }) {
            AppFilterTabs(labels, selectedIndex, icons, onSelect)
        } else {
            ScrollingTabRow(labels, selectedIndex, icons, onSelect)
        }
    }
}

@Composable
private fun ScrollingTabRow(labels: List<String>, selectedIndex: Int, icons: List<Int>, onSelect: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val colors = MaterialTheme.colorScheme
    val surface = colors.surface
    PrimaryScrollableTabRow(selectedTabIndex = selectedIndex, scrollState = scroll, edgePadding = 0.dp,
        minTabWidth = 64.dp, modifier = Modifier.drawWithContent {
            drawContent()
            val fade = minOf(14.dp.toPx(), size.width / 2)
            val transparent = surface.copy(alpha = 0f)
            val ltr = layoutDirection == LayoutDirection.Ltr
            if (if (ltr) scroll.canScrollBackward else scroll.canScrollForward) {
                drawRect(Brush.horizontalGradient(listOf(surface, transparent), endX = fade), size = Size(fade, size.height))
            }
            if (if (ltr) scroll.canScrollForward else scroll.canScrollBackward) {
                val start = size.width - fade
                drawRect(Brush.horizontalGradient(listOf(transparent, surface), startX = start, endX = size.width),
                    topLeft = Offset(start, 0f), size = Size(fade, size.height))
            }
        }, containerColor = surface,
        indicator = { TabRowDefaults.PrimaryIndicator(Modifier.tabIndicatorOffset(selectedIndex), height = 3.dp) },
        divider = { HorizontalDivider(color = colors.outlineVariant.copy(alpha = .7f)) }) {
        labels.forEachIndexed { index, label ->
            AppTextTab(label, index == selectedIndex, icons.getOrNull(index), horizontalPadding = 10.dp) { onSelect(index) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppTextTab(label: String, selected: Boolean, icon: Int?, horizontalPadding: Dp = 0.dp, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val tint = when {
        pressed && selected -> colors.primary.copy(alpha = .78f)
        selected -> colors.primary
        pressed -> colors.onSurface
        else -> colors.onSurfaceVariant
    }
    CompositionLocalProvider(LocalRippleConfiguration provides null) {
        Tab(selected = selected, onClick = onSelect, interactionSource = source,
            unselectedContentColor = colors.onSurfaceVariant) {
            Column(Modifier.widthIn(max = 240.dp)
                .then(if (focused) Modifier.border(1.dp, colors.primary.copy(alpha = .65f), AppShapes.control) else Modifier)
                .padding(horizontal = horizontalPadding, vertical = if (icon == null) 13.dp else 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (icon != null) Icon(painterResource(icon), null, Modifier.size(20.dp), tint = tint)
                Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = FontWeight.Medium, color = tint, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun AppSectionTabs(
    labels: List<String>, selectedIndex: Int, enabled: Boolean = true,
    preview: (@Composable (Int) -> Unit)? = null,
    onSelect: (Int) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = AppShapes.container,
        color = if (preview == null) colors.surfaceContainerLow else Color.Transparent,
        border = if (preview == null) BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .75f)) else null) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inset = 4.dp
            val content = Modifier.padding(inset)
            val minWidth = (if (preview != null || labels.size > 3) 56.dp else 76.dp) * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val available = maxWidth - inset * 2
            val scrollable = available < minWidth * labels.size + 4.dp * (labels.size - 1)
            val selectedTab = remember { BringIntoViewRequester() }
            if (scrollable) LaunchedEffect(selectedIndex, available, labels, minWidth) {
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
                        }.padding(horizontal = 6.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
                        preview?.invoke(index)
                        Text(label, style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}
