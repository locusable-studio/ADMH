package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.capture.*
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.domain.memory.DailyMemorySummary
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.ui.components.AppShapes
import com.locusable.admh.ui.components.disclosureClick
import kotlinx.coroutines.CancellationException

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
    val result=data?.result?.let { com.locusable.admh.domain.memory.DailySummaryContent.decode(it.toString()) }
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
    val preview = remember(result.encoded) {
        result.body.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") }.orEmpty()
    }
    MemorySummaryCard(result.title, preview, { onOpen(result.encoded) },
        overline = appText(R.string.memory_daily_summary),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer)
    if (!data?.error.isNullOrBlank()) Text(com.locusable.admh.localizedMessage(data!!.error),
        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun DailyMemoryDetail(result: com.locusable.admh.domain.memory.DailySummaryContent, day: MemoryDay, onBack: () -> Unit) {
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val back: () -> Unit = { focus.clearFocus(); onBack() }
    androidx.activity.compose.BackHandler(onBack = back)
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    com.locusable.admh.ui.settings.SettingsScaffold(bottomBar = {
        com.locusable.admh.ui.settings.SettingsBottomBack(appText(R.string.all_day_memory), back)
    }) { padding ->
        com.locusable.admh.ui.components.AppCollectionList(state, padding, header = {
            com.locusable.admh.ui.settings.SettingsPageTitle(result.title)
        }) {
        item(key = "body") {
            com.locusable.admh.ui.assistant.ConversationMessageText(
                content = result.body, fromUser = false, style = MaterialTheme.typography.bodyMedium)
        }
        val highlights = result.highlights
        if (highlights.size > 0) {
            item(key = "highlight-title") {
                Text(appText(R.string.memory_daily_highlights), style = MaterialTheme.typography.titleSmall)
            }
            items(highlights.size, key = { "highlight-$it" }) { index ->
                val highlight = highlights[index]
                val period = com.locusable.admh.domain.memory.DayPeriod.at(highlight.startedAt, day.zone)
                val label = when (period) {
                    com.locusable.admh.domain.memory.DayPeriod.EARLY_MORNING -> R.string.day_period_early_morning
                    com.locusable.admh.domain.memory.DayPeriod.MORNING -> R.string.day_period_morning
                    com.locusable.admh.domain.memory.DayPeriod.NOON -> R.string.day_period_noon
                    com.locusable.admh.domain.memory.DayPeriod.AFTERNOON -> R.string.day_period_afternoon
                    com.locusable.admh.domain.memory.DayPeriod.EVENING -> R.string.day_period_evening
                }
                Surface(shape = AppShapes.groupedItem(index, highlights.size), color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(appText(label), style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(highlight.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        }
    }
}
