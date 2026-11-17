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
internal fun DailyMemoryCard(day: MemoryDay, onOpen: (String) -> Unit) {
    if (day.end > System.currentTimeMillis()) return
    val context=LocalContext.current
    val revision by DailyMemoryStore.changes.collectAsState()
    var summary by remember(day) { mutableStateOf<DailyMemorySummary?>(null) }
    var failed by remember(day) { mutableStateOf(false) }
    var retry by remember(day) { mutableIntStateOf(0) }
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
    val preview = remember(result.toString()) {
        result.getString("body").lineSequence().map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") }.orEmpty()
    }
    MemorySummaryCard(result.getString("title"), preview, { onOpen(result.toString()) },
        overline = appText(R.string.memory_daily_summary),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
    if (!data?.error.isNullOrBlank()) Text(com.locusable.admh.localizedMessage(data!!.error),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun DailyMemoryDetail(result: org.json.JSONObject, day: MemoryDay, onBack: () -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val back: () -> Unit = { focus.clearFocus(); onBack() }
    androidx.activity.compose.BackHandler(onBack = back)
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    com.locusable.admh.ui.settings.SettingsScaffold(bottomBar = {
        com.locusable.admh.ui.settings.SettingsBottomBack(appText(R.string.all_day_memory), back)
    }) { padding ->
        com.locusable.admh.ui.components.AppCollectionList(state, padding, header = {
            com.locusable.admh.ui.settings.SettingsPageTitle(result.getString("title"))
        }) {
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
}
