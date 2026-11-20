package com.locusable.admh.ui.assistant

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

@Composable
internal fun ReasoningSummaryRow(summary: String, running: Boolean, color: Color) {
    ConversationMessageText(
        summary,
        fromUser = false,
        style = MaterialTheme.typography.bodySmall,
        streaming = running,
        compact = true,
        textColor = color,
    )
}
