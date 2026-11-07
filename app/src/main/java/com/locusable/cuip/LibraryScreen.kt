package com.locusable.cuip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.locusable.cuip.speech.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun AppIcon(resource: Int, description: String? = null) {
    Icon(painterResource(resource), contentDescription = description)
}

internal fun durationLabel(milliseconds: Int): String = "%d:%02d".format(milliseconds / 60000, milliseconds / 1000 % 60)

private fun dateLabel(timestamp: Long): String {
    val day = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (day) {
        LocalDate.now() -> "今天"
        LocalDate.now().minusDays(1) -> "昨天"
        else -> day.format(DateTimeFormatter.ofPattern("M月d日 · yyyy"))
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LibraryScreen(
    assistantEnabled: Boolean,
    recordings: List<SavedRecording>,
    playingId: String?,
    playbackPosition: Int,
    playbackLoading: Boolean,
    onPlay: (SavedRecording) -> Unit,
    onArchive: (SavedRecording) -> Unit,
    onPreview: () -> Unit,
    onSetAssistant: () -> Unit,
    notificationsAllowed: Boolean = true,
    exactAllowed: Boolean = true,
    onNotifications: () -> Unit = {},
    onExactAlarm: () -> Unit = {},
    targetRecordId: String? = null,
    onTargetHandled: () -> Unit = {},
    onArchiveItem: (String, String) -> Unit = { _, _ -> }
) {
    var selectedLocation by rememberSaveable { mutableStateOf<String?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var profile by rememberSaveable { mutableStateOf<com.locusable.cuip.ai.AiProfile?>(null) }
    var deletingId by rememberSaveable { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf("all") }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(targetRecordId, recordings.firstOrNull { it.id == targetRecordId }?.archived) {
        if (targetRecordId != null) { settings = false; profile = null; category = if (recordings.firstOrNull { it.id == targetRecordId }?.archived == true) "archived" else "all"; query = "" }
    }
    val deleting =
 recordings.firstOrNull { it.id == deletingId }
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val models = remember { ModelStore.get(context) }
    val model by models.state.collectAsState()
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    BackHandler(!settings && category == "archived") { category = "all"; query = "" }
    BackHandler(settings) { if (profile != null) profile = null else settings = false }
    if (deleting != null) AlertDialog(
        onDismissRequest = { deletingId = null },
        title = { Text("归档这条记录？") },
        text = { Text("归档后不再显示在首页，文字和语音保留，可在「归档记录」中查看。") },
        confirmButton = { TextButton(
            onClick = { onArchive(deleting); deletingId = null },
            colors = ButtonDefaults.textButtonColors()
        ) { Text("归档") } },
        dismissButton = { TextButton(onClick = { deletingId = null }) { Text("取消") } }
    )
    selectedLocation?.let { location ->
        val names = recordings.asSequence().filter { !it.archived && it.category == "item" }
            .flatMap { it.items.asSequence() }
            .filter { !it.archived && it.location.trim() == location.trim() }
            .filter { it.name.isNotBlank() }.distinctBy { it.name.trim() }.toList()
        ModalBottomSheet(
            onDismissRequest = { selectedLocation = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 560.dp),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(location, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                        Text("${names.size} 件物品", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(names) { item ->
                    val name = item.name
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ItemSymbol(item.symbol, size = 28.dp, tint = MaterialTheme.colorScheme.tertiary)
                    Text(name,

                        modifier = Modifier.weight(1f).padding(vertical = 14.dp),
                        style = MaterialTheme.typography.bodyLarge)
                    IconButton(onClick = { onArchiveItem(name, location) }, colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) { AppIcon(R.drawable.ic_archive, "归档$name") }
                    }
                }
                if (names.isEmpty()) item { Text("此位置还没有物品", Modifier.padding(vertical = 16.dp)) }
            }
        }
    }
    Scaffold(

        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface), horizontalAlignment = Alignment.CenterHorizontally) {
            TopAppBar(
                title = { Text(profile?.title ?: if (settings) "设置" else if (category == "archived") "归档记录" else "Cuip", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = {
                    if (settings || category == "archived") IconButton(onClick = { if (profile != null) profile = null else if (settings) settings = false else { category = "all"; query = "" } }) {
                        AppIcon(R.drawable.ic_back, "返回")
                    }
                },
                actions = {
                    if (!settings) {
                        IconButton(onClick = { settings = true }) { AppIcon(R.drawable.ic_settings, "设置") }
                    }
                },
                scrollBehavior = scroll
            )
            if (!settings) TextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { contentDescription = "搜索记录" },
                singleLine = true, shape = MaterialTheme.shapes.extraLarge,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
                placeholder = { Text("搜索记录") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                leadingIcon = { AppIcon(R.drawable.ic_search) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { AppIcon(R.drawable.ic_close, "清空搜索") } }
            )
            }
        },
        floatingActionButton = {
            if (!settings && category != "archived") FloatingActionButton(
                onClick = onPreview,
                modifier = Modifier.size(56.dp),
                shape = CircleShape
            ) {
                AppIcon(R.drawable.ic_mic, "记录")
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
when {
    profile != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
        .verticalScroll(rememberScrollState()).padding(24.dp)) {
        key(profile) { com.locusable.cuip.ai.AiSettingsCard(profile!!) }
    }
                settings -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
    SettingsSection("语音输入") {
        Card(onClick = onSetAssistant, modifier = Modifier.fillMaxWidth()) {
            ListItem(headlineContent = { Text("默认数字助理") },
                supportingContent = { Text(if (assistantEnabled) "已设为 Cuip" else "未设为 Cuip") },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                trailingContent = { SettingsChevron() })
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(20.dp)) { ModelDownloadCard(models) }
        }
    }
    SettingsSection("智能处理") {
        com.locusable.cuip.ai.AiProfile.entries.forEach { entry ->
            AiConfigurationRow(entry) { profile = entry }
        }
        com.locusable.cuip.symbols.EmbeddingModelCard()
    }
    SettingsSection("待办提醒") {
        com.locusable.cuip.reminders.ReminderAccess(notificationsAllowed, exactAllowed, onNotifications, onExactAlarm, showAll = true)
    }
    SettingsSection("外观") {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
    val dynamic by com.locusable.cuip.ui.theme.ThemePreference.state(context).collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("跟随系统配色", style = MaterialTheme.typography.bodyLarge)
                Text(if (dynamic) "使用壁纸中的颜色" else "使用应用配色", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = dynamic, onCheckedChange = { com.locusable.cuip.ui.theme.ThemePreference.setDynamic(context, it) },
                modifier = Modifier.semantics { contentDescription = "跟随系统配色" })
        }
    }
} else Text("跟随系统深浅模式", style = MaterialTheme.typography.bodyMedium)

    }
    SettingsSection("记录") {
        Card(onClick = { category = "archived"; query = ""; settings = false }, modifier = Modifier.fillMaxWidth()) {
            ListItem(headlineContent = { Text("归档记录") },
                supportingContent = { Text("查看已归档的记录") },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                trailingContent = { SettingsChevron() })
        }
    }
}

                else -> {
                    val filtered = remember(recordings, query, category) { recordings.filter {
                        (if (category == "archived") it.archived else !it.archived) &&
                            (it.text.contains(query.trim(), ignoreCase = true) || it.reminderText.contains(query.trim(), ignoreCase = true) ||
                                it.items.any { item -> item.name.contains(query.trim(), true) || item.location.contains(query.trim(), true) }) } }
                    val today = java.time.LocalDate.now()
                    val groups = remember(filtered, today) { filtered.groupBy { dateLabel(it.createdAt) } }
                    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                    LaunchedEffect(targetRecordId, filtered) {
                        val target = targetRecordId ?: return@LaunchedEffect
                        var index = 0
                        if (recordings.any { !it.archived && it.category == "todo" && it.reminderState != "done" }) index++
                        if (model != ModelState.Ready) index++
                        for ((_, entries) in groups) {
                            index++
                            val offset = entries.indexOfFirst { it.id == target }
                            if (offset >= 0) { listState.scrollToItem(index + offset); onTargetHandled(); break }
                            index += entries.size
                        }
                    }
                    LazyColumn(state = listState, modifier = Modifier.widthIn
(max = 840.dp).fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = if (category == "archived") 24.dp else 104.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {

                        if (recordings.any { !it.archived && it.category == "todo" && it.reminderState != "done" }) item {
                            com.locusable.cuip.reminders.ReminderAccess(notificationsAllowed, exactAllowed, onNotifications, onExactAlarm)
                        }
                        if (model != ModelState.Ready) item {
                            Card(onClick = { settings = true }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                                ListItem(headlineContent = { Text("下载语音模型") }, supportingContent = { Text("下载后即可离线转写语音") },
                                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                        headlineColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        supportingColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                        leadingIconColor = MaterialTheme.colorScheme.onSurfaceVariant),
                                    leadingContent = { AppIcon(R.drawable.ic_mic) })
                            }
                        }
                        if (filtered.isEmpty()) item {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) { AppIcon(if (query.isBlank()) R.drawable.ic_mic else R.drawable.ic_search) }
                                }
                                Text(if (query.isNotBlank()) "没有找到记录" else if (category == "todo") "还没有待办" else if (category == "item") "还没有物品记录" else if (category == "note") "还没有笔记" else if (category == "archived") "还没有归档记录" else "还没有记录", style = MaterialTheme.typography.titleLarge)
                                Text(if (query.isNotBlank()) "试试其他关键词" else if (category == "todo") "说出要做的事和时间，Cuip 会帮你记住。" else if (category == "item") "说出物品放在哪里，下次就能快速找到。" else if (category == "archived") "归档的记录会保留在这里。" else "点击「记录」，文字和语音将自动保存。", style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                        groups.forEach { (date, entries) ->
                            item(key = "date-$date") { Text(date, Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                            items(entries, key = { it.id }) { recording ->
                                Card(modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                    Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        RecordContent(recording, onLocationClick = { selectedLocation = it })
                                        FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            PlaybackButton(recording, playingId, playbackPosition, playbackLoading, onPlay)
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (!recording.archived) IconButton(onClick = { deletingId = recording.id }, colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                                                AppIcon(R.drawable.ic_archive, "归档记录")
                                            }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackButton(recording: SavedRecording, playingId: String?, position: Int, loading: Boolean, onPlay: (SavedRecording) -> Unit) {
    val active = playingId == recording.id
    val elapsed = if (active && !loading) position.coerceIn(0, recording.durationMillis) else 0
    val progress = elapsed.toFloat() / recording.durationMillis.coerceAtLeast(1)
    TextButton(onClick = { onPlay(recording) },
        modifier = Modifier.heightIn(min = 48.dp).semantics {
            stateDescription = if (active) { if (loading) "正在加载" else "正在播放" } else "未播放"
        },
        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            if (active) CircularProgressIndicator(progress = { progress },
                modifier = Modifier.size(30.dp).clearAndSetSemantics { },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.16f),
                strokeWidth = 2.dp)
            AppIcon(if (active) R.drawable.ic_pause else R.drawable.ic_play,
                if (active) "停止播放" else "播放语音")
        }
        Spacer(Modifier.width(8.dp))
        Text(if (active) durationLabel(elapsed) + " / " + durationLabel(recording.durationMillis) else durationLabel(recording.durationMillis),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun AiConfigurationRow(profile: com.locusable.cuip.ai.AiProfile, onClick: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var summary by remember(profile) { mutableStateOf("正在读取配置") }
    val settingsRevision by com.locusable.cuip.ai.AiSettings.changes.collectAsState()
    LaunchedEffect(profile, settingsRevision) {
        summary = try {
            val config = com.locusable.cuip.ai.AiSettings.load(context, profile)
            val state = if (config.verified) "已验证" else "未验证"
            if (config.model.isBlank()) state else config.model + " · " + state
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (_: Exception) { "无法读取配置" }
    }
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(profile.title, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_back), null, Modifier.size(20.dp).then(Modifier.graphicsLayer { rotationZ = 180f }))
        }
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 4.dp, bottom = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun SettingsChevron() {
    Icon(painterResource(R.drawable.ic_back), null,
        Modifier.size(20.dp).graphicsLayer { rotationZ = 180f })
}
