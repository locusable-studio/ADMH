package com.locusable.cuip

import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.unit.sp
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
        LocalDate.now() -> appText(R.string.today)
        LocalDate.now().minusDays(1) -> appText(R.string.yesterday)
        else -> day.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(AppLanguage.locale()))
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
    var settingsPage by rememberSaveable { mutableStateOf<String?>(null) }
    var notificationRecordId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var microphoneAllowed by rememberMicrophoneAllowed()
    val permissionsNeedAction = !microphoneAllowed || !notificationsAllowed ||
        (android.os.Build.VERSION.SDK_INT >= 31 && !exactAllowed) || !assistantEnabled
    val settingsAttention = rememberSettingsAttention(microphoneAllowed,
        recordings.any { !it.archived && it.aiState == "awaiting_model" })
    LaunchedEffect(targetRecordId, recordings.firstOrNull { it.id == targetRecordId }?.archived) {
        recordings.firstOrNull { it.id == targetRecordId }?.let { target ->
            notificationRecordId = target.id.takeUnless { target.archived }
            settings = false; profile = null; settingsPage = null; query = ""
        }
    }
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val models = remember { ModelStore.get(context) }
    val export = rememberRecordExport()
    val settingsScroll = rememberScrollState()
    val scroll = key(settings, profile, settingsPage) {
        TopAppBarDefaults.pinnedScrollBehavior()
    }
val detailOpen = !settings || profile != null || (settingsPage != null && settingsPage != "权限" && settingsPage != "关于")
val navigateBack: () -> Unit = {
    focusManager.clearFocus()
    when {
        profile != null -> profile = null
        !settings -> { settings = true; notificationRecordId = null; query = ""; settingsPage = "记录" }
        settingsPage == "语音模型" -> settingsPage = "语音输入"
        settingsPage == "向量模型" -> settingsPage = "模型设置"
        else -> settingsPage = null
    }
}
val backProgress = remember { androidx.compose.animation.core.Animatable(0f) }
var backFromLeft by remember { mutableStateOf(true) }
val backScope = rememberCoroutineScope()
androidx.activity.compose.PredictiveBackHandler(enabled = detailOpen) { events ->
    try {
        events.collect { event ->
            backFromLeft = event.swipeEdge == androidx.activity.BackEventCompat.EDGE_LEFT
            backProgress.snapTo(event.progress)
        }
        navigateBack()
        backProgress.snapTo(0f)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        backScope.launch { backProgress.animateTo(0f) }
        throw cancelled
    }
}
MaterialTheme(typography = com.locusable.cuip.ui.theme.Typography) {
    Scaffold(

        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
topBar = {
            if (!settings) {

            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer), horizontalAlignment = Alignment.CenterHorizontally) {
            MaterialTheme(typography = Typography()) {
                TopAppBar(
                    title = { Text(settingLabel(profile?.title ?: settingsPage ?: if (settings) "Cuip Assistant" else if (notificationRecordId != null) appText(R.string.record_details) else appText(R.string.archive_records))) },
                    navigationIcon = {
                        if (detailOpen && WindowInsets.isImeVisible) {
                            IconButton(onClick = navigateBack) { AppIcon(R.drawable.ic_back, appText(R.string.back)) }
                        }
                    },
                    scrollBehavior = scroll
                )
            }
            if (!settings && notificationRecordId == null) TextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).semantics { contentDescription = appText(R.string.search_archive) },
                singleLine = true, shape = MaterialTheme.shapes.extraLarge,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
                placeholder = { Text(appText(R.string.search_archive)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                leadingIcon = { AppIcon(R.drawable.ic_search) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { AppIcon(R.drawable.ic_close, appText(R.string.clear_search)) } }
            )
            }
            }
        },

        bottomBar = {
            Box(Modifier.fillMaxWidth().navigationBarsPadding().imePadding(), contentAlignment = Alignment.Center) {
                if (!WindowInsets.isImeVisible) Box(Modifier.padding(horizontal = 16.dp, vertical = 16.dp)) {
                    val detail = if (!settings) {
                        if (notificationRecordId != null) appText(R.string.record_details) else appText(R.string.archive_records)
                    } else profile?.title ?: settingsPage?.takeUnless { it == "权限" || it == "关于" }
                    SettingsBottomBar(settingsPage, detail,
                        onBack = navigateBack,
                        permissionsNeedAction = permissionsNeedAction,
                        onSelect = { settingsPage = it; profile = null; settings = true })
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
androidx.compose.animation.Crossfade(targetState = Triple(settings, profile, settingsPage), animationSpec = androidx.compose.animation.core.tween(300), label = "settingsPage", modifier = Modifier.fillMaxSize().graphicsLayer { val progress = backProgress.value; scaleX = 1f - 0.08f * progress; scaleY = scaleX; translationX = (if (backFromLeft) 1 else -1) * 16.dp.toPx() * progress; shape = RoundedCornerShape(32.dp * progress); clip = progress > 0f }) { (displaySettings, displayProfile, displayPage) ->
Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
when {
    displayProfile != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
        .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(displayProfile.title), navigateBack)
        key(displayProfile) { com.locusable.cuip.ai.AiSettingsCard(displayProfile!!) }
    }
displayPage == "权限" -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
    .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(settingLabel("权限"))
if (!permissionsNeedAction) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(painterResource(R.drawable.ic_granted), null, Modifier.size(28.dp))
            Column {
                Text(appText(R.string.ready), style = MaterialTheme.typography.titleMedium)
                Text(appText(R.string.permissions_ready), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)), verticalArrangement = Arrangement.spacedBy(4.dp)) {

    MicrophonePermissionRow(microphoneAllowed) { microphoneAllowed = it }
    PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.notification_permission), appText(R.string.notification_description), notificationsAllowed, onNotifications)
    if (android.os.Build.VERSION.SDK_INT >= 31)
        PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.exact_permission), appText(R.string.exact_description), exactAllowed, onExactAlarm)
    PermissionStatusCard(R.drawable.ic_mic, appText(R.string.assistant_permission), appText(R.string.assistant_description), assistantEnabled, onSetAssistant)
}
}
displayPage == "关于" -> AboutSettingsPage()
    displayPage in listOf("外观", "语音输入", "模型设置", "记录") -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)), navigateBack)
        when (displayPage) {
"外观" -> SettingsGroup {
ThemeModeCard()
        if (android.os.Build.VERSION.SDK_INT >= 31) {
    val dynamic by com.locusable.cuip.ui.theme.ThemePreference.state(context).collectAsState()
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().toggleable(value = dynamic, role = Role.Switch,
            onValueChange = { com.locusable.cuip.ui.theme.ThemePreference.setDynamic(context, it) }).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.dynamic_colors), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text(appText(R.string.dynamic_description), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = dynamic, onCheckedChange = null)
        }
    }
}


}
"语音输入" -> SettingsGroup {

        VoiceOptions()
val speechState by models.state.collectAsState()
SettingsNavigationRow("语音模型", if (speechState == ModelState.Ready) appText(R.string.speech_downloaded) else appText(R.string.manage_speech)) { settingsPage = "语音模型" }


}
"模型设置" -> SettingsGroup {

        com.locusable.cuip.ai.AiProfile.entries.forEach { entry ->
            AiConfigurationRow(entry) { profile = entry }
        }
        SettingsRow("向量模型", appText(R.string.manage_embedding), R.drawable.ic_ai) { settingsPage = "向量模型" }

}
"记录" -> SettingsGroup {
RecordExportRow(export)
SettingsRow(appText(R.string.archive_records), icon = R.drawable.ic_archive) { query = ""; settings = false; settingsPage = null }

}
        }
    }

displayPage != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)), navigateBack)
        if (displayPage == "语音模型") Surface(shape = RoundedCornerShape(24.dp), color = settingsContainerColor()) {
            Column(Modifier.padding(16.dp)) { ModelDownloadCard(models, standalone = true) }
        } else com.locusable.cuip.symbols.EmbeddingModelCard()
    }

displaySettings -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(settingsScroll)
    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle("Cuip Assistant")
    DataMigrationBanner {
        settingsPage = "向量模型"
    }
    SettingsGroup {
        SettingsRow("外观", appText(R.string.appearance_summary), icon = R.drawable.ic_appearance) { settingsPage = "外观" }
        SettingsRow("语音输入", appText(R.string.voice_summary), icon = R.drawable.ic_mic) { settingsPage = "语音输入" }
        SettingsRow("模型设置", appText(if (settingsAttention.models) R.string.settings_models_need_action else R.string.models_summary),
            icon = R.drawable.ic_ai) { settingsPage = "模型设置" }
        SettingsRow("记录", appText(R.string.records_summary), icon = R.drawable.ic_note) { settingsPage = "记录" }
    }
}

                else -> {
                    val filtered = remember(recordings, query, notificationRecordId) {
                        val term = query.trim()
                        fun matches(value: String) = value.contains(term, ignoreCase = true)
                        recordings.filter { record ->
                            record.intakeComplete &&
                                (if (notificationRecordId != null) record.id == notificationRecordId else record.archived) &&
                                (matches(record.text) || matches(record.reminderTitle) ||
                                    record.measurementEntry?.let { matches(it.metric) || matches(it.quantity) } == true ||
                                    record.ledgerEntry?.let { entry ->
                                        matches(entry.amount) || matches(entry.amountLabel) ||
                                            entry.people.any(::matches) || entry.items.any(::matches)
                                    } == true ||
                                    record.items.any { matches(it.name) || matches(it.location) })
                        }
                    }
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
(max = 840.dp).fillMaxSize().imePadding(),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {

                        if (filtered.isEmpty()) item {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (WindowInsets.isImeVisible) 12.dp else 40.dp),
                                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                if (!WindowInsets.isImeVisible) Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.secondaryContainer) {
                                    Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) { AppIcon(if (query.isBlank()) R.drawable.ic_archive else R.drawable.ic_search) }
                                }
                                Text(if (query.isNotBlank()) appText(R.string.no_results) else appText(R.string.empty_archive), style = MaterialTheme.typography.titleLarge)
                                Text(if (query.isNotBlank()) appText(R.string.search_again) else appText(R.string.archive_hint), style = MaterialTheme.typography.bodyMedium,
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
            stateDescription = if (active) { if (loading) appText(R.string.loading) else if (paused) appText(R.string.paused) else appText(R.string.playing) } else appText(R.string.not_playing)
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
                if (active && !paused) { if (recording.archived) appText(R.string.pause) else appText(R.string.stop_playback) } else if (active) appText(R.string.resume) else appText(R.string.play))
        }
        Spacer(Modifier.width(8.dp))
        Text(if (active) durationLabel(elapsed) + " / " + durationLabel(recording.durationMillis) else durationLabel(recording.durationMillis),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun AiConfigurationRow(profile: com.locusable.cuip.ai.AiProfile, onClick: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var summary by remember(profile) { mutableStateOf(appText(R.string.loading_config)) }
    val settingsRevision by com.locusable.cuip.ai.AiSettings.changes.collectAsState()
    LaunchedEffect(profile, settingsRevision) {
        summary = try {
            val config = com.locusable.cuip.ai.AiSettings.load(context, profile)
            val state = if (config.verified) appText(R.string.verified) else appText(R.string.unverified)
            if (config.model.isBlank()) state else config.model + " · " + state
        } catch (error: kotlinx.coroutines.CancellationException) { throw error }
        catch (_: Exception) { appText(R.string.read_config_failed) }
    }
    SettingsRow(profile.title, summary, R.drawable.ic_ai, onClick = onClick)
}

@Composable
internal fun SettingsChevron() {
    Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun SettingsNavigationRow(title: String, summary: String, onClick: () -> Unit) {
    SettingsRow(title, summary, onClick = onClick)
}

@Composable
internal fun settingsContainerColor() = MaterialTheme.colorScheme.surface

@Composable
internal fun MicrophonePermissionRow(allowed: Boolean, onPermissionChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val activity = androidx.activity.compose.LocalActivity.current
    val permission = android.Manifest.permission.RECORD_AUDIO
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val requestPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        onPermissionChanged(granted)
        showSettings = !granted && activity != null &&
            !androidx.core.app.ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }
    LaunchedEffect(allowed) { if (allowed) showSettings = false }
    PermissionStatusCard(R.drawable.ic_mic, appText(R.string.microphone), appText(R.string.microphone_description), allowed) {
        requestPermission.launch(permission)
    }
    if (showSettings) AlertDialog(
        onDismissRequest = { showSettings = false },
        title = { Text(appText(R.string.allow_microphone)) },
        text = { Text(appText(R.string.microphone_settings)) },
        confirmButton = {
            TextButton(onClick = {
                showSettings = false
                context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:${context.packageName}")))
            }) { Text(appText(R.string.open_settings)) }
        },
        dismissButton = { TextButton(onClick = { showSettings = false }) { Text(appText(R.string.cancel)) } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsPageTitle(title: String, onBack: (() -> Unit)? = null) {
    val titleHeight = with(androidx.compose.ui.platform.LocalDensity.current) { 48.sp.toDp() }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = titleHeight),
        verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null && WindowInsets.isImeVisible) {
            IconButton(onClick = onBack) { AppIcon(R.drawable.ic_back, appText(R.string.back)) }
        }
        Text(title, Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun AboutSettingsPage() {
    val context = LocalContext.current
    val info = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(settingLabel("关于"))
Column(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Surface(shape = androidx.compose.foundation.shape.CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
        Icon(painterResource(R.mipmap.ic_launcher_monochrome), null, Modifier.size(104.dp), tint = MaterialTheme.colorScheme.primary)
    }
    Text("Cuip Assistant", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium,
        fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
    Text(appText(R.string.about_tagline), Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(appText(R.string.version), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(info.versionName ?: "—", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.primary)
                Text(appText(R.string.build_number, info.longVersionCode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SettingsGroup { LanguageSetting() }
    }
}
