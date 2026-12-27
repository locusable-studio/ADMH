package com.locusable.admh.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.locusable.admh.R
import com.locusable.admh.ui.theme.panel

@Composable
internal fun AppDropdownArrow(
    expanded: Boolean, description: String? = null, size: Dp = 16.dp, tint: Color = LocalContentColor.current,
    modifier: Modifier = Modifier,
) {
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, tween(180), label = "dropdown")
    Icon(painterResource(R.drawable.ic_expand), description, modifier.size(size).graphicsLayer { rotationZ = rotation }, tint)
}

private data class DropdownPosition(
    val alignEnd: Boolean, val gap: Int, val above: Int, val below: Int,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ): IntOffset {
        val alignRight = alignEnd == (layoutDirection == LayoutDirection.Ltr)
        val x = if (alignRight) anchorBounds.right - popupContentSize.width else anchorBounds.left
        val up = popupContentSize.height > below && above > below
        val y = if (up) anchorBounds.top - gap - popupContentSize.height else anchorBounds.bottom + gap
        return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
    }
}

@Composable
internal fun BoxScope.AppDropdownPopup(
    width: Dp, onDismiss: () -> Unit, alignEnd: Boolean = false, content: @Composable () -> Unit,
) {
    val density = LocalDensity.current
    val insets = WindowInsets.safeDrawing
    val windowHeight = LocalWindowInfo.current.containerSize.height
    var top by remember { mutableIntStateOf(0) }
    var height by remember { mutableIntStateOf(0) }
    Box(Modifier.matchParentSize().onGloballyPositioned {
        top = it.positionInWindow().y.toInt()
        height = it.size.height
    }) {
        if (height == 0) return@Box
        val gap = with(density) { 6.dp.roundToPx() }
        val inset = gap + with(density) { 8.dp.roundToPx() }
        val below = windowHeight - insets.getBottom(density) - top - height - inset
        val above = top - insets.getTop(density) - inset
        val available = with(density) { maxOf(above, below).toDp().coerceAtLeast(48.dp) }
        Popup(popupPositionProvider = DropdownPosition(alignEnd, gap, above, below),
            onDismissRequest = onDismiss, properties = PopupProperties(focusable = true)) {
            Surface(
                Modifier.width(width).heightIn(max = available),
                shape = AppShapes.container, shadowElevation = 2.dp,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = MaterialTheme.colorScheme.panel, contentColor = MaterialTheme.colorScheme.onSurface, content = content,
            )
        }
    }
}

@Composable
internal fun BoxScope.AppChoiceDropdown(
    width: Dp, selectedIndex: Int, onDismiss: () -> Unit, alignEnd: Boolean = false,
    items: LazyListScope.() -> Unit,
) {
    AppDropdownPopup(width, onDismiss, alignEnd) {
        LazyColumn(Modifier.selectableGroup().padding(8.dp), state = rememberLazyListState(selectedIndex.coerceAtLeast(0)),
            verticalArrangement = Arrangement.spacedBy(4.dp), content = items)
    }
}
