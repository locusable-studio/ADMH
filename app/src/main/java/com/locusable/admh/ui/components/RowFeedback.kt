package com.locusable.admh.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.semantics.Role

@Composable
internal fun Modifier.rowFeedback(source: MutableInteractionSource, shape: Shape = AppShapes.control): Modifier {
    val pressed by source.collectIsPressedAsState()
    val focused by source.collectIsFocusedAsState()
    val opacity = animateFloatAsState(if (pressed || focused) .09f else 0f,
        animationSpec = tween(if (pressed) 40 else 130), label = "rowPress")
    val color = MaterialTheme.colorScheme.onSurface
    return drawBehind {
        if (opacity.value > 0f) drawOutline(shape.createOutline(size, layoutDirection, this), color, alpha = opacity.value)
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
