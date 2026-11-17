package com.locusable.admh.ui.memory

import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.DailyMemorySummary
import com.locusable.admh.data.memory.DailyMemoryStore

import com.locusable.admh.capture.*

import com.locusable.admh.ui.components.disclosureClick
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppShapes
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.format.DateTimeFormatter

@Composable
internal fun DailyMemoryCard(day: MemoryDay) {
    if (day.end > System.currentTimeMillis()) return
    val context=LocalContext.current
    val revision by DailyMemoryStore.changes.collectAsState()
    var summary by remember(day) { mutableStateOf<DailyMemorySummary?>(null) }
    var failed by remember(day) { mutableStateOf(false) }
    var retry by remember(day) { mutableIntStateOf(0) }
    var expanded by rememberSaveable(day.date.toString(),day.zone.id) { mutableStateOf(false) }
    LaunchedEffect(day,revision,retry) {
        try {
            summary=DailyMemoryStore.read(context,day)
            failed=false
        } catch(e: CancellationException) { throw e }
        catch(_: Exception) { failed=true }
    }
    val data=summary
    val result=data?.result
    if(failed) {
        com.locusable.admh.ui.components.AppErrorState(appText(R.string.read_failed)) { retry++ }
        return
    }
if (result == null) {
        if (!data?.error.isNullOrBlank()) {
            Surface(shape = AppShapes.container, color = MaterialTheme.colorScheme.errorContainer) {
                Text(com.locusable.admh.localizedMessage(data!!.error),
                    Modifier.fillMaxWidth().padding(com.locusable.admh.ui.components.CollectionCardPadding),
                    color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
            }
        }
        return
    }
    val offset = day.zone.rules.getOffset(Instant.ofEpochMilli(day.start)).id.let { if (it == "Z") "UTC" else "UTC$it" }
    val subtitle = day.date.toString() + " · " + offset
    Surface(shape = AppShapes.container, color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer) {
        Column(Modifier.fillMaxWidth().disclosureClick(appText(R.string.memory_daily_read)) { expanded = true }
            .padding(com.locusable.admh.ui.components.CollectionCardPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(appText(R.string.memory_daily_summary), style = MaterialTheme.typography.labelMedium)
            Text(result.getString("title"), style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.75f))
            val preview = remember(result.toString()) {
                result.getString("body").lineSequence().map { it.trim() }
                    .firstOrNull { it.isNotBlank() && !it.startsWith("#") }.orEmpty()
            }
            if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!data?.error.isNullOrBlank()) Text(com.locusable.admh.localizedMessage(data!!.error),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (expanded) MemoryReadingDialog(result.getString("title"), subtitle, onDismiss = { expanded = false }) {
        item(key = "body") {
            com.locusable.admh.ui.assistant.ConversationMessageText(
                content = result.getString("body"), fromUser = false, style = MaterialTheme.typography.bodyMedium)
        }
        val highlights = result.getJSONArray("highlights")
        if (highlights.length() > 0) {
            item(key = "highlight-title") {
                Text(appText(R.string.memory_daily_highlights), style = MaterialTheme.typography.titleSmall)
            }
            items(highlights.length(), key = { "highlight-$it" }) { index ->
                val highlight = highlights.getJSONObject(index)
                fun time(key: String) = Instant.ofEpochMilli(highlight.getLong(key)).atZone(day.zone)
                    .format(DateTimeFormatter.ofPattern("HH:mm"))
                Surface(shape = AppShapes.groupedItem(index, highlights.length()), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(time("started_at") + "–" + time("ended_at"), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(highlight.getString("text"), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
