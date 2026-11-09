package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.cuip.speech.SavedRecording

internal fun clarificationQuestion(issue: String): String {
    if (issue.isNotBlank() && issue !in com.locusable.cuip.ai.IntakeReview.issues) return issue
    return appText(when (issue) {
    "time" -> R.string.conversation_question_time
    "amount" -> R.string.conversation_question_amount
    "reference" -> R.string.conversation_question_reference
    else -> R.string.conversation_question_other
})
}

@Composable
internal fun IntakeConversationContent(record: SavedRecording, question: String, modifier: Modifier = Modifier, confirmationDetails: String = "") {
    val showingAuthorization = record.aiState == "needs_confirmation" && confirmationDetails.isNotBlank()
    val scroll = rememberScrollState()
    LaunchedEffect(record.text, record.aiState, record.aiError, question, scroll.maxValue) {
        scroll.animateScrollTo(0)
    }
    Surface(modifier.fillMaxWidth().testTag("intake-conversation").keepPanelOpen(),
        shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.heightIn(max = 220.dp).verticalScroll(scroll).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showingAuthorization) {
                Text(question, style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(confirmationDetails, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(appText(R.string.operation_confirm), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            } else Text(when (record.aiState) {
                "needs_confirmation" -> question
                "awaiting_model" -> appText(R.string.conversation_model_required)
                "error" -> listOfNotNull(record.aiError.takeIf { it.isNotBlank() }?.let(::localizedMessage),
                    appText(R.string.conversation_failed)).joinToString("\n")
                else -> record.aiError.ifBlank { appText(R.string.conversation_processing) }
            }, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
            if (!showingAuthorization) Text(record.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
