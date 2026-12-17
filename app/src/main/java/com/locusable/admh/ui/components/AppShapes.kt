package com.locusable.admh.ui.components

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

internal object AppShapes {
    val container = RoundedCornerShape(19.dp)

    val floating = RoundedCornerShape(16.dp)

    val control = RoundedCornerShape(14.dp)

    val outgoingBubble = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 5.dp, bottomStart = 20.dp)
    val incomingBubble = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 5.dp)

    fun groupedItem(index: Int, count: Int) = RoundedCornerShape(
        topStart = if (index == 0) 16.dp else 4.dp,
        topEnd = if (index == 0) 16.dp else 4.dp,
        bottomStart = if (index == count - 1) 16.dp else 4.dp,
        bottomEnd = if (index == count - 1) 16.dp else 4.dp)
}
