package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.locusable.cuip.speech.SavedRecording
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun RecordContent(record: SavedRecording) {

    val label = when (record.category) { "todo" -> appText(R.string.todo); "item" -> appText(R.string.item); "ledger" -> appText(R.string.ledger); "measurement" -> appText(R.string.measurement); "note" -> appText(R.string.note); else -> appText(R.string.records) }
    val icon = when (record.category) { "todo" -> if (record.archived) R.drawable.ic_archive else R.drawable.ic_reminder; "item" -> R.drawable.ic_inventory; "ledger" -> R.drawable.ic_ledger; "measurement" -> R.drawable.ic_measurement; else -> R.drawable.ic_note }
    val foreground = recordForegroundColor(record.category, record.colorIndex)
    val accent = foreground.copy(alpha = 0.8f)
    val insetColor = foreground.copy(alpha = 0.06f).compositeOver(recordContainerColor(record.category, record.colorIndex))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (record.aiState == "pending" && !record.archived) ClassificationIndicator(size = 16.dp, color = accent)
            else Icon(painterResource(icon), null, Modifier.size(16.dp), tint = accent)
            Text(label, style = MaterialTheme.typography.labelMedium, color = accent)
            Spacer(Modifier.weight(1f))
            Text(record.timeLabel, style = MaterialTheme.typography.labelMedium, color = accent)
        }
        when (record.category) {
            "ledger" -> LedgerCardContent(record)
            "measurement" -> record.measurementEntry?.let { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(entry.metric, style = MaterialTheme.typography.titleMedium, color = foreground)
                    Text(entry.quantity, style = MaterialTheme.typography.headlineMedium.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold, color = foreground)
                }
                HorizontalDivider(color = accent.copy(alpha = 0.20f))
                Text(record.displayText, style = MaterialTheme.typography.bodyMedium, color = accent)
            }
            "todo" -> {
                val done = record.reminderState == "done"
                val delivered = record.reminderState == "delivered"
                Text(record.reminderTitle.ifBlank { appText(R.string.task) },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
                    color = if (done) accent else foreground)
                val due = record.reminderAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
                if (due != null && !done && !record.archived && record.aiState != "pending") {
                    val timeLabel = reminderTimeLabel(record.reminderAt!!)
                    Surface(shape = MaterialTheme.shapes.medium,
                        color = insetColor,
                        contentColor = foreground) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(16.dp))
                                Text(if (delivered) appText(R.string.reminded) else appText(R.string.remind), style = MaterialTheme.typography.labelMedium)
                            }
                            Text(timeLabel,
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    Text(when {
                        record.archived -> appText(R.string.archived_reminder)
                        done -> appText(R.string.completed)
                        record.aiState == "pending" -> appText(R.string.confirming_time)
                        else -> appText(R.string.missing_time)
                    }, style = MaterialTheme.typography.bodyMedium, color = accent)
                }
            }
            "item" -> {
                val visibleItems = record.items.filter { record.archived || !it.archived }
                val centered = visibleItems.size == 1
                visibleItems.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(color = foreground.copy(alpha = 0.2f))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start)) {
                            ItemSymbol(item.symbol, size = 28.dp, tint = foreground)
                            Text(item.name, modifier = Modifier.weight(1f, fill = !centered),
                                textAlign = if (centered) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold, color = foreground)
                        }
                        Row(modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(insetColor).heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = MaterialTheme.shapes.small, color = Color.Transparent,
                                contentColor = accent) {
                                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.ic_location), null, Modifier.size(18.dp))
                                }
                            }
                            Text(item.location.ifBlank { appText(R.string.missing_location) },
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (item.location.isBlank()) accent else foreground)
                        }
                    }
                }
                if (record.items.isEmpty()) Text(
                    if (record.aiState == "pending") appText(R.string.extracting_item) else appText(R.string.no_location),
                    style = MaterialTheme.typography.bodyMedium, color = accent)
            }
            else -> if (record.archived) {
                Text(record.displayText, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp), color = foreground)
            } else SelectionContainer(Modifier.fillMaxWidth()) {
                Text(record.displayText, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
                    color = foreground)
            }
        }
        if (record.aiState == "pending" && record.category != "todo" && record.category != "item") {
            Text(if (record.category == "pending") appText(R.string.classifying) else appText(R.string.organizing),
                style = MaterialTheme.typography.bodySmall, color = accent)
        }
        if (record.aiState == "error" || record.aiError.isNotBlank()) Text(record.aiError.ifBlank { appText(R.string.analysis_incomplete) },
            style = MaterialTheme.typography.bodySmall, color = accent)
    }
}
