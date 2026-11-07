package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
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
internal fun RecordContent(record: SavedRecording, onLocationClick: (String) -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val label = when (record.category) { "todo" -> "待办"; "item" -> "物品"; "note" -> "笔记"; else -> "记录" }
    val icon = when (record.category) { "todo" -> R.drawable.ic_reminder; "item" -> R.drawable.ic_inventory; else -> R.drawable.ic_note }
    val accent = colors.onSurfaceVariant
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(icon), null, Modifier.size(16.dp), tint = accent)
            Text(label, style = MaterialTheme.typography.labelMedium, color = accent)
            Spacer(Modifier.weight(1f))
            Text(record.timeLabel, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        }
        when (record.category) {
            "todo" -> {
                val done = record.reminderState == "done"
                val delivered = record.reminderState == "delivered"
                Text(record.reminderText.ifBlank { record.text },
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (done) TextDecoration.LineThrough else TextDecoration.None,
                    color = if (done) colors.onSurfaceVariant else colors.onSurface)
                val due = record.reminderAt?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()) }
                if (due != null && !done && record.aiState != "pending") {
                    val today = LocalDate.now()
                    val day = when (due.toLocalDate()) {
                        today -> "今天"
                        today.plusDays(1) -> "明天"
                        else -> due.format(DateTimeFormatter.ofPattern(if (due.year == today.year) "M月d日" else "yyyy年M月d日"))
                    }
                    Surface(shape = MaterialTheme.shapes.medium,
                        color = if (delivered) colors.surfaceContainerHigh else colors.primaryContainer,
                        contentColor = if (delivered) colors.onSurfaceVariant else colors.onPrimaryContainer) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(painterResource(R.drawable.ic_schedule), null, Modifier.size(16.dp))
                                Text(if (delivered) "已提醒" else "提醒", style = MaterialTheme.typography.labelMedium)
                            }
                            Text("$day  ${due.format(DateTimeFormatter.ofPattern("HH:mm"))}",
                                style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                                fontWeight = FontWeight.SemiBold)
                        }
                    }
                } else {
                    Text(when {
                        done -> "已完成"
                        record.aiState == "pending" -> "正在确认提醒时间"
                        else -> "时间未明确 · 未设置提醒"
                    }, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                }
                if (record.reminderText.isNotBlank()) OriginalText(record.text)
            }
            "item" -> {
                val visibleItems = record.items.filter { record.archived || !it.archived }
                val centered = visibleItems.size == 1
                visibleItems.forEachIndexed { index, item ->
                    if (index > 0) HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start)) {
                            ItemSymbol(item.symbol, size = 28.dp, tint = colors.tertiary)
                            Text(item.name, modifier = Modifier.weight(1f, fill = !centered),
                                textAlign = if (centered) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                        }
                        Row(modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerLow).clickable(enabled = item.location.isNotBlank(), onClickLabel = "查看此位置的物品") { onLocationClick(item.location) }.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = MaterialTheme.shapes.small, color = colors.surfaceContainerLow,
                                contentColor = colors.onSurfaceVariant) {
                                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.ic_location), null, Modifier.size(18.dp))
                                }
                            }
                            Text(item.location.ifBlank { "位置未明确" },
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (item.location.isBlank()) colors.onSurfaceVariant else colors.onSurface)
                        }
                    }
                }
                if (record.items.isEmpty()) Text(
                    if (record.aiState == "pending") "正在识别物品和位置" else "尚未提取到物品位置",
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                OriginalText(record.text)
            }
            else -> SelectionContainer(Modifier.fillMaxWidth()) {
                Text(record.displayText, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 28.sp),
                    color = colors.onSurface)
            }
        }
        if (record.aiState == "pending" && record.category != "todo" && record.category != "item") {
            Text(if (record.category == "pending") "正在分类" else "正在整理",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (record.aiState == "error") Text(record.aiError.ifBlank { "分析未完成" },
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}

@Composable
private fun OriginalText(text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        SelectionContainer(Modifier.fillMaxWidth()) {
            Text(text, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 24.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
