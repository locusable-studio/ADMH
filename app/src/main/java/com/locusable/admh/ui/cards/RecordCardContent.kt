package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    var editingReminder by remember(record.id) { mutableStateOf(false) }
    Column(Modifier.padding(com.locusable.admh.ui.components.CollectionCardPadding),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        RecordContent(record)
        if (record.category == "todo" && !record.archived && !record.todoCompleted) Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            if (record.hasActiveReminder) Text(reminderTimeLabel(record.reminderAt!!), Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            TextButton(onClick = { editingReminder = true }, enabled = record.intakeComplete,
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(appText(R.string.todo_set_reminder), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (editingReminder && !record.todoCompleted && !record.archived) TodoReminderDialog(record) { editingReminder = false }
}
