package com.locusable.admh.capture

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.settings.SettingsBottomBack
import kotlinx.coroutines.CancellationException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun MemoryTimelineScreen(backTitle: String = appText(R.string.home), onBack: () -> Unit) {
    val context = LocalContext.current
    val displayPreferences = remember(context) { context.getSharedPreferences("memory-display", android.content.Context.MODE_PRIVATE) }
    var hideShort by remember { mutableStateOf(displayPreferences.getBoolean("hide-single-character", false)) }
    val revision by MemoryStore.changes.collectAsState()
    val vectorRevision by MemoryVectors.changes.collectAsState()
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val searchRevision = if (query.isNotBlank()) vectorRevision else 0L
    var memories by remember(query) { mutableStateOf<List<MemorySegment>>(emptyList()) }
    var requestedPages by remember(query) { mutableIntStateOf(1) }
    var retry by remember { mutableIntStateOf(0) }
    var more by remember(query) { mutableStateOf(false) }
    var error by remember(query) { mutableStateOf(false) }
    var requestGeneration by remember { mutableLongStateOf(0) }
    var loading by remember(query) { mutableStateOf(true) }
    LaunchedEffect(query, revision, searchRevision, requestedPages, retry) {
        val request = ++requestGeneration
        loading = true
        try {
            if (query.isNotBlank()) kotlinx.coroutines.delay(250)
            val keepThrough = if (query.isBlank()) memories.lastOrNull() else null
            val page = loadTimelinePages(requestedPages, 50, keepThrough,
                reached = { row, old -> row.startedAt < old.startedAt || (row.startedAt == old.startedAt && row.id <= old.id) },
                fetch = { offset, cursor ->
                    if (query.isNotBlank()) MemoryVectors.search(context, query.trim(), offset = offset, limit = 50)
                    else MemoryStore.list(context, "", cursor?.startedAt ?: Long.MAX_VALUE, cursor?.id ?: "\uffff")
                })
            memories = page.rows.distinctBy { it.id }
            more = page.hasMore
            error = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
        finally { if (requestGeneration == request) loading = false }
    }
    val visibleMemories = remember(memories, hideShort) {
        if (hideShort) memories.filterNot { isSingleCharacterMemory(it.text) } else memories
    }
    MaterialTheme {

    SettingsScaffold(bottomBar = { SettingsBottomBack(backTitle, onBack) }) { padding ->
        LazyColumn(modifier = Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = padding, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { SettingsPageTitle(appText(R.string.all_day_memory), description = appText(R.string.memory_raw_hint)) }
            item { com.locusable.admh.ui.components.AppSearchField(query, { query = it.take(300) }, appText(R.string.search_memory)) }
            item(key = "short-filter") {
                com.locusable.admh.ui.settings.SettingsGroup {
                    com.locusable.admh.ui.settings.OptionSwitch(
                        appText(R.string.memory_short_filter), appText(R.string.memory_short_filter_hint), hideShort) {
                        hideShort = it
                        displayPreferences.edit().putBoolean("hide-single-character", it).apply()
                    }
                }
            }
            if (error) item { com.locusable.admh.ui.components.AppErrorState(appText(R.string.read_failed)) { retry++ } }
            if (!loading && !error && visibleMemories.isEmpty()) item { com.locusable.admh.ui.components.AppEmptyState(appText(if (query.isNotBlank() || memories.isNotEmpty()) R.string.no_results else R.string.memory_empty), if (hideShort && memories.isNotEmpty()) appText(R.string.memory_short_filter_empty) else if (query.isNotBlank()) appText(R.string.search_again) else null) }
            items(visibleMemories, key = { it.id }) { memory ->
                Card(Modifier.fillMaxWidth(), shape = com.locusable.admh.ui.components.AppShapes.container,
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(Instant.ofEpochMilli(memory.startedAt).atZone(ZoneId.systemDefault())
                            .format(DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")) + when(memory.speaker.status) {
                                "matched" -> " · " + memory.speakerName.orEmpty()
                                "other" -> " · " + appText(R.string.speaker_other)
                                "unidentified" -> " · " + appText(R.string.speaker_unknown)
                                else -> ""
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(memory.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (more) item { OutlinedButton(onClick = { requestedPages = maxOf(requestedPages, (memories.size + 49) / 50) + 1 }, enabled = !loading, modifier = Modifier.fillMaxWidth()) { Text(appText(R.string.memory_load_more)) } }
        }
    }
    }
}
