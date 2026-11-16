package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun recordContainerColor(category: String, colorIndex: Int = 6) =
    customRecordColor(com.locusable.admh.domain.card.resolvedRecordColor(colorIndex, category))

@Composable
internal fun recordForegroundColor(category: String, colorIndex: Int = 6) =
    customRecordForeground(com.locusable.admh.domain.card.resolvedRecordColor(colorIndex, category))

@Composable
internal fun RecordCardContent(
    record: CardRecord,
    onArchive: (CardRecord) -> Unit,
    archiveEnabled: Boolean = true,
    showColors: Boolean = false,
    onSetColor: (suspend (String, Int) -> Boolean)? = null,
) {
    val scope = rememberCoroutineScope()
    var savingColor by remember(record.id) { mutableStateOf(false) }
    var colorError by remember(record.id) { mutableStateOf(false) }
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RecordContent(record, colorControl = if (showColors && !record.archived) ({
            RecordColorControl(record.category, record.colorIndex, !savingColor && onSetColor != null) { color ->
                if (!savingColor && onSetColor != null) {
                    savingColor = true
                    colorError = false
                    scope.launch {
                        try { colorError = !onSetColor(record.id, color) }
                        catch (error: CancellationException) { throw error }
                        catch (_: Exception) { colorError = true }
                        finally { savingColor = false }
                    }
                }
            }
        }) else null)
        if (colorError) Text(appText(R.string.color_save_failed), style = MaterialTheme.typography.bodySmall)
        if (record.memorySources.isNotEmpty() && record.category == "todo" && record.reminderAt == null)
            Text(appText(R.string.memory_todo_candidate), style = MaterialTheme.typography.labelSmall)
    }
}
