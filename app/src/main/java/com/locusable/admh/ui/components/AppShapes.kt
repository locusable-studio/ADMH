package com.locusable.admh.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

internal object AppShapes {
    val container = RoundedCornerShape(16.dp)

    val floating = RoundedCornerShape(16.dp)

    val control = RoundedCornerShape(12.dp)

    val outgoingBubble = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 5.dp, bottomStart = 18.dp)
    val incomingBubble = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomEnd = 18.dp, bottomStart = 5.dp)

    fun groupedItem(index: Int, count: Int, connected: Boolean = false): RoundedCornerShape {
        val inner = if (connected) 0.dp else 4.dp
        val top = if (index == 0) 16.dp else inner
        val bottom = if (index == count - 1) 16.dp else inner
        return RoundedCornerShape(top, top, bottom, bottom)
    }
}
