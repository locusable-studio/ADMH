package com.locusable.cuip

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
    onSetAssistant: () -> Unit,
    notificationsAllowed: Boolean = true,
    exactAllowed: Boolean = true,
    onNotifications: () -> Unit = {},
    onExactAlarm: () -> Unit = {},
    targetRecordId: String? = null,
    onTargetHandled: () -> Unit = {},
    playbackPaused: Boolean = false
) {
    var settings by rememberSaveable { mutableStateOf(true) }
    var profile by rememberSaveable { mutableStateOf<com.locusable.cuip.ai.AiProfile?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(targetRecordId, recordings.firstOrNull { it.id == targetRecordId }?.archived) {
        if (targetRecordId != null && recordings.any { it.id == targetRecordId && it.archived }) { settings = false; profile = null; query = "" }
    }
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val models = remember { ModelStore.get(context) }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    BackHandler(!settings || profile != null) {
        if (profile != null) profile = null else { settings = true; query = "" }
    }
    Scaffold(

        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface), horizontalAlignment = Alignment.CenterHorizontally) {
            TopAppBar(
                title = { Text(profile?.title ?: if (settings) "Cuip Assistant" else "归档记录", style = MaterialTheme.typography.headlineSmall) },
                navigationIcon = {
                    if (!settings || profile != null) IconButton(onClick = { if (profile != null) profile = null else { settings = true; query = "" } }) {
                        AppIcon(R.drawable.ic_back, "返回")
                    }
                },
                scrollBehavior = scroll
            )
            if (!settings) TextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { contentDescription = "搜索归档记录" },
                singleLine = true, shape = MaterialTheme.shapes.extraLarge,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
                placeholder = { Text("搜索归档记录") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                leadingIcon = { AppIcon(R.drawable.ic_search) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { AppIcon(R.drawable.ic_close, "清空搜索") } }
            )
            }
        },

    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
when {
    profile != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
        .verticalScroll(rememberScrollState()).padding(24.dp)) {
        key(profile) { com.locusable.cuip.ai.AiSettingsCard(profile!!) }
    }
                settings -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
    SettingsSection("外观") {
        val themeMode by com.locusable.cuip.ui.theme.ThemePreference.modeState(context).collectAsState()
        var choosingTheme by remember { mutableStateOf(false) }
        Card(onClick = { choosingTheme = true }, modifier = Modifier.fillMaxWidth()) {
            ListItem(headlineContent = { Text("主题模式") }, supportingContent = { Text(themeMode.label) },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant, trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant),
                trailingContent = { SettingsChevron() })
        }
        if (choosingTheme) AlertDialog(onDismissRequest = { choosingTheme = false },
            title = { Text("主题模式") },
            text = {
                Column(Modifier.selectableGroup()) {
                    com.locusable.cuip.ui.theme.ThemeMode.entries.forEach { option ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = themeMode == option, role = androidx.compose.ui.semantics.Role.RadioButton,
                                onClick = { com.locusable.cuip.ui.theme.ThemePreference.setMode(context, option); choosingTheme = false })
                            .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            RadioButton(selected = themeMode == option, onClick = null)
                            Text(option.label)
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { choosingTheme = false }) { Text("取消") } })

        if (android.os.Build.VERSION.SDK_INT >= 31) {
    val dynamic by com.locusable.cuip.ui.theme.ThemePreference.state(context).collectAsState()
    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("动态配色", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text("使用系统提供的主题颜色", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = dynamic, onCheckedChange = { com.locusable.cuip.ui.theme.ThemePreference.setDynamic(context, it) },
                modifier = Modifier.semantics { contentDescription = "动态配色" })
        }
    }
}

    }
    SettingsSection("语音输入") {
        Card(onClick = onSetAssistant, modifier = Modifier.fillMaxWidth()) {
            ListItem(headlineContent = { Text("默认数字助理") },
                supportingContent = { Text(if (assistantEnabled) "已设为 Cuip" else "未设为 Cuip") },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant, trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant),
                trailingContent = { SettingsChevron() })
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 20.dp)) { ModelDownloadCard(models) }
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
    SettingsSection("记录") {
        Card(onClick = { query = ""; settings = false }, modifier = Modifier.fillMaxWidth()) {
            ListItem(headlineContent = { Text("归档记录") },
                supportingContent = { Text("查看已归档的记录") },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant, trailingIconColor = MaterialTheme.colorScheme.onSurfaceVariant),
                trailingContent = { SettingsChevron() })
        }
    }
}

                else -> {
                    val filtered = remember(recordings, query) { recordings.filter {
                        it.archived &&
                            (it.text.contains(query.trim(), ignoreCase = true) || it.reminderText.contains(query.trim(), ignoreCase = true) ||
                                it.items.any { item -> item.name.contains(query.trim(), true) || item.location.contains(query.trim(), true) }) } }
                    val today = java.time.LocalDate.now()
                    val groups = remember(filtered, today) { filtered.groupBy { dateLabel(it.createdAt) } }
                    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                    LaunchedEffect(targetRecordId, filtered) {
                        val target = targetRecordId ?: return@LaunchedEffect
                        var index = 0
                        for ((_, entries) in groups) {
                            index++
                            val offset = entries.indexOfFirst { it.id == target }
                            if (offset >= 0) { listState.scrollToItem(index + offset); onTargetHandled(); break }
                            index += entries.size
                        }
                    }
                    LazyColumn(state = listState, modifier = Modifier.widthIn
(max = 840.dp).fillMaxSize(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {

                        if (filtered.isEmpty()) item {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 72.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) { AppIcon(if (query.isBlank()) R.drawable.ic_archive else R.drawable.ic_search) }
                                }
                                Text(if (query.isNotBlank()) "没有找到记录" else "暂无归档记录", style = MaterialTheme.typography.titleLarge)
                                Text(if (query.isNotBlank()) "请尝试其他关键词" else "已归档的记录将显示在这里", style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                            }
                        }
                        groups.forEach { (date, entries) ->
                            item(key = "date-$date") { Text(date, Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
                                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                            items(entries, key = { it.id }) { recording ->
                                Surface(modifier = Modifier.fillMaxWidth(), shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                                    color = recordContainerColor(recording.category, recording.colorIndex), contentColor = recordForegroundColor(recording.category, recording.colorIndex),
                                    shadowElevation = 2.dp,
                                    border = androidx.compose.foundation.BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))) {
                                    RecordCardContent(recording, playingId, playbackPosition, playbackLoading, onPlay, onArchive,
                                        playbackPaused = playbackPaused)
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
internal fun PlaybackButton(recording: SavedRecording, playingId: String?, position: Int, loading: Boolean, onPlay: (SavedRecording) -> Unit, enabled: Boolean = true, paused: Boolean = false) {
    val active = playingId == recording.id
    val elapsed = if (active && !loading) position.coerceIn(0, recording.durationMillis) else 0
    val progress = elapsed.toFloat() / recording.durationMillis.coerceAtLeast(1)
    TextButton(onClick = { onPlay(recording) }, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics {
            stateDescription = if (active) { if (loading) "正在加载" else if (paused) "已暂停" else "正在播放" } else "未播放"
        },
        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            if (active) CircularProgressIndicator(progress = { progress },
                modifier = Modifier.size(30.dp).clearAndSetSemantics { },
                color = LocalContentColor.current,
                trackColor = LocalContentColor.current.copy(alpha = 0.16f),
                strokeWidth = 2.dp)
            AppIcon(if (active && !paused) R.drawable.ic_pause else R.drawable.ic_play,
                if (active && !paused) { if (recording.archived) "暂停播放" else "停止播放" } else if (active) "继续播放" else "播放语音")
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
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(profile.title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(painterResource(R.drawable.ic_back), null, Modifier.size(20.dp).then(Modifier.graphicsLayer { rotationZ = 180f }))
        }
    }
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, Modifier.padding(start = 16.dp, bottom = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun SettingsChevron() {
    Icon(painterResource(R.drawable.ic_back), null,
        Modifier.size(20.dp).graphicsLayer { rotationZ = 180f })
}
