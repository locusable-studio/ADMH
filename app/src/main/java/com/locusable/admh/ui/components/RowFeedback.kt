package com.locusable.admh.ui.components

import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun Modifier.rowFeedback(source: MutableInteractionSource, shape: Shape = AppShapes.control,
    pressOpacity: Float = .055f): Modifier {
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    return drawBehind {
        if (pressed || focused) {
            val outline = shape.createOutline(size, layoutDirection, this)
            if (pressed) drawOutline(outline, colors.primary, alpha = pressOpacity)
            if (focused) drawOutline(outline, colors.primary, alpha = .65f, style = Stroke(1.dp.toPx()))
        }
    }
}

@Composable
internal fun Modifier.rowClick(
    enabled: Boolean = true,
    shape: Shape = AppShapes.control,
    label: String? = null,
    role: Role? = null,
    onClick: () -> Unit,
): Modifier {
    val source = remember { MutableInteractionSource() }
    return rowFeedback(source, shape).clickable(interactionSource = source, indication = null,
        enabled = enabled, onClickLabel = label, role = role, onClick = onClick)
}
