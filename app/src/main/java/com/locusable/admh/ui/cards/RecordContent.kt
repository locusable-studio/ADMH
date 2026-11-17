package com.locusable.admh.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord

@Composable
internal fun RecordContent(record: CardRecord, colorControl: (@Composable () -> Unit)? = null) {

    val label = when (record.category) { "todo" -> appText(R.string.todo); "item" -> appText(R.string.item); "ledger" -> appText(R.string.ledger); "measurement" -> appText(R.string.measurement); "note" -> appText(R.string.note); else -> appText(R.string.records) }
    val icon = when (record.category) { "todo" -> if (record.archived) R.drawable.ic_archive else R.drawable.ic_reminder; "item" -> R.drawable.ic_inventory; "ledger" -> R.drawable.ic_ledger; "measurement" -> R.drawable.ic_measurement; else -> R.drawable.ic_note }
    val heading = cardHeading(record)
    val foreground = recordForegroundColor(record.category, record.colorIndex)
    val accent = foreground.copy(alpha = 0.8f)
    val insetColor = foreground.copy(alpha = 0.06f).compositeOver(recordContainerColor(record.category, record.colorIndex))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().heightIn(min = if (colorControl != null) 48.dp else 24.dp).zIndex(1f), contentAlignment = Alignment.CenterStart) {
            Row(Modifier.fillMaxWidth().padding(end = if (colorControl != null) 48.dp else 0.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (record.aiState == "pending" && !record.archived) ClassificationIndicator(size = 16.dp, color = accent)
                else Icon(painterResource(icon), null, Modifier.size(16.dp), tint = accent)
                Text(label, style = MaterialTheme.typography.labelMedium, color = accent)
                Spacer(Modifier.weight(1f))
                Text(record.timeLabel, style = MaterialTheme.typography.labelMedium, color = accent)
            }
            if (colorControl != null) Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) { colorControl() }
        }
        if (heading.isNotBlank()) Text(com.locusable.admh.ui.components.searchHighlight(heading), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = foreground)
        when (record.category) {
            "ledger" -> LedgerCardContent(record)
            "measurement" -> record.measurementEntry?.let { entry ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(com.locusable.admh.ui.components.searchHighlight(entry.metric), style = if (heading.isBlank()) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelMedium, color = foreground)
                    Text(com.locusable.admh.ui.components.searchHighlight(entry.quantity), style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                        fontWeight = FontWeight.SemiBold, color = foreground)
                }
            }
            "todo" -> Text(com.locusable.admh.ui.components.searchHighlight(record.todoTitle.ifBlank { appText(R.string.task) }),
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = foreground)
            "item" -> {
                val visibleItems = record.items.filter { record.archived || !it.archived }
                visibleItems.forEach { item ->
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ItemSymbol(item.symbol, size = 24.dp, tint = foreground)
                            Text(com.locusable.admh.ui.components.searchHighlight(item.name), modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold, color = foreground)
                        }
                        Row(modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(insetColor).heightIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = MaterialTheme.shapes.small, color = Color.Transparent,
                                contentColor = accent) {
                                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.ic_location), null, Modifier.size(18.dp))
                                }
                            }
                            Text(com.locusable.admh.ui.components.searchHighlight(item.location.ifBlank { appText(R.string.missing_location) }),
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
                Text(com.locusable.admh.ui.components.searchHighlight(record.displayText), style = MaterialTheme.typography.bodyMedium, color = foreground)
            } else SelectionContainer(Modifier.fillMaxWidth()) {
                Text(com.locusable.admh.ui.components.searchHighlight(record.displayText), style = MaterialTheme.typography.bodyMedium,
                    color = foreground)
            }
        }
        val tags = record.tags.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (tags.isNotEmpty()) Text(com.locusable.admh.ui.components.searchHighlight(tags.joinToString("  ") { "#$it" }),
            style = MaterialTheme.typography.labelMedium, color = accent)
    }
}
