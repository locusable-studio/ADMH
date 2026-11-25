package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.admh.domain.card.CardRecord

@Composable
internal fun recordContainerColor() = MaterialTheme.colorScheme.surfaceContainerLow

@Composable
internal fun recordForegroundColor() = MaterialTheme.colorScheme.onSurface

@Composable
internal fun RecordCardContent(
    record: CardRecord,
    onArchive: (CardRecord) -> Unit,
    archiveEnabled: Boolean = true,
) {
    Column(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RecordContent(record)
        if (record.category == "todo" && !record.archived && !record.todoCompleted && record.hasActiveReminder) {
            Text(reminderTimeLabel(record.reminderAt!!), style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary)
        }
    }
}
