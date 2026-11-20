package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun ReasoningSummaryRow(summary: String, running: Boolean, color: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            appText(R.string.chat_reasoning_summary),
            color = color,
            style = MaterialTheme.typography.labelMedium,
        )
        ConversationMessageText(
            summary,
            fromUser = false,
            style = MaterialTheme.typography.bodySmall,
            streaming = running,
            compact = true,
            textColor = color,
        )
    }
}
