package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp

@Composable
internal fun ConversationBubble(fromUser: Boolean, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.layout { measurable, constraints ->
            val maxWidth = if (constraints.hasBoundedWidth) {
                (constraints.maxWidth * 0.86f).toInt().coerceAtLeast(constraints.minWidth)
            } else constraints.maxWidth
            val bubble = measurable.measure(constraints.copy(maxWidth = maxWidth))
            layout(bubble.width, bubble.height) { bubble.placeRelative(0, 0) }
        },
        shape = AppShapes.container,
        color = if (fromUser) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Box(Modifier.padding(12.dp)) { content() }
    }
}
