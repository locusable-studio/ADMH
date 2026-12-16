package com.locusable.admh.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role

@Composable
internal fun Modifier.rowFeedback(source: MutableInteractionSource, shape: Shape = AppShapes.control): Modifier {
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    return if (pressed || focused) background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), shape) else this
}

@Composable
internal fun Modifier.rowClick(
    enabled: Boolean = true,
    shape: Shape = AppShapes.control,
    label: String? = null,
    role: Role? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    if (onLongClick != null) return rowFeedback(source, shape).combinedClickable(
        interactionSource = source, indication = null, enabled = enabled, onClickLabel = label, role = role,
        onLongClick = onLongClick, onClick = onClick)
    return rowFeedback(source, shape).clickable(interactionSource = source, indication = null,
        enabled = enabled, onClickLabel = label, role = role, onClick = onClick)
}
