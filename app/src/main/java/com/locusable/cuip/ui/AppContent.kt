package com.locusable.cuip.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.ai.AiProfile
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.speech.*
import com.locusable.cuip.speech.ModelState
import com.locusable.cuip.speech.SpeechModelStore
import com.locusable.cuip.ui.assistant.ModelDownloadCard
import com.locusable.cuip.ui.library.RecordExportRow
import com.locusable.cuip.ui.library.rememberRecordExport
import com.locusable.cuip.ui.settings.AboutSettingsPage
import com.locusable.cuip.ui.settings.AiConfigurationRow
import com.locusable.cuip.ui.settings.DataMigrationBanner
import com.locusable.cuip.ui.settings.MicrophonePermissionRow
import com.locusable.cuip.ui.settings.PermissionStatusCard
import com.locusable.cuip.ui.settings.SettingsScaffold
import com.locusable.cuip.ui.settings.SettingsGroup
import com.locusable.cuip.ui.settings.SettingsNavigationRow
import com.locusable.cuip.ui.settings.SettingsPageTitle
import com.locusable.cuip.ui.settings.SettingsRow
import com.locusable.cuip.ui.settings.ThemeModeCard
import com.locusable.cuip.ui.settings.VoiceOptions
import com.locusable.cuip.ui.settings.rememberMicrophoneAllowed
import com.locusable.cuip.ui.settings.rememberSettingsAttention
import com.locusable.cuip.ui.settings.settingLabel
import com.locusable.cuip.ui.settings.settingsContainerColor
import com.locusable.cuip.ui.theme.ThemePreference
import com.locusable.cuip.ui.theme.Typography
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AppContent(
    assistantEnabled: Boolean,
    recordings: List<CardRecord>,
    onArchive: (CardRecord) -> Unit,
    onSetAssistant: () -> Unit,
    notificationsAllowed: Boolean = true,
    exactAllowed: Boolean = true,
    onNotifications: () -> Unit = {},
    onExactAlarm: () -> Unit = {},
    targetRecordId: String? = null,
    onTargetHandled: () -> Unit = {},
    initialSettings: Boolean = false,
    onSetColor: (suspend (String, Int) -> Boolean)? = null,
) {
    var settings by rememberSaveable { mutableStateOf(initialSettings) }
    var archivedLibrary by rememberSaveable { mutableStateOf(false) }
    var profile by rememberSaveable { mutableStateOf<AiProfile?>(null) }
    var settingsPage by rememberSaveable { mutableStateOf<String?>(null) }
    var notificationRecordId by rememberSaveable { mutableStateOf<String?>(null) }
    var microphoneAllowed by rememberMicrophoneAllowed()
    val permissionsNeedAction = !microphoneAllowed || !notificationsAllowed ||
        (android.os.Build.VERSION.SDK_INT >= 31 && !exactAllowed) || !assistantEnabled
    val settingsAttention = rememberSettingsAttention(microphoneAllowed,
        recordings.any { !it.archived && it.aiState == "awaiting_model" })
    LaunchedEffect(targetRecordId, recordings.firstOrNull { it.id == targetRecordId }?.archived) {
        recordings.firstOrNull { it.id == targetRecordId }?.let { target ->
            notificationRecordId = target.id
            settings = false; profile = null; settingsPage = null
        }
    }
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val models = remember { SpeechModelStore.get(context) }
    val export = rememberRecordExport()
    val settingsScroll = rememberScrollState()
val detailOpen = settings || archivedLibrary || notificationRecordId != null
val navigateBack: () -> Unit = {
    focusManager.clearFocus()
    when {
        profile != null -> profile = null
        !settings && notificationRecordId != null -> { notificationRecordId = null; archivedLibrary = false }
        !settings && archivedLibrary -> { settings = true; archivedLibrary = false; settingsPage = "记录" }
        settingsPage == "语音模型" -> settingsPage = "语音输入"
        settingsPage == "向量模型" -> settingsPage = "模型设置"
        settingsPage != null -> settingsPage = null
        else -> settings = false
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
MaterialTheme(typography = androidx.compose.material3.Typography(), shapes = Shapes()) {
    SettingsScaffold { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
androidx.compose.animation.Crossfade(targetState = Triple(settings, profile, settingsPage), animationSpec = androidx.compose.animation.core.tween(300), label = "settingsPage", modifier = Modifier.fillMaxSize().graphicsLayer { val progress = backProgress.value; scaleX = 1f - 0.08f * progress; scaleY = scaleX; translationX = (if (backFromLeft) 1 else -1) * 16.dp.toPx() * progress; shape = RoundedCornerShape(32.dp * progress); clip = progress > 0f }) { (displaySettings, displayProfile, displayPage) ->
Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
when {
    displayProfile != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(displayProfile.title), navigateBack)
        key(displayProfile) { com.locusable.cuip.ui.settings.AiSettingsCard(displayProfile!!) }
    }
displayPage == "权限" -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
    .verticalScroll(rememberScrollState()).padding(padding),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(settingLabel("权限"), navigateBack)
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
displayPage == "关于" -> AboutSettingsPage(padding, navigateBack)
    displayPage in listOf("外观", "语音输入", "模型设置", "记录") -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)), navigateBack)
        when (displayPage) {
"外观" -> SettingsGroup {
ThemeModeCard()
        if (android.os.Build.VERSION.SDK_INT >= 31) {
    val dynamic by ThemePreference.state(context).collectAsState()
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().toggleable(value = dynamic, role = Role.Switch,
            onValueChange = { ThemePreference.setDynamic(context, it) }).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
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

        AiProfile.entries.forEach { entry ->
            AiConfigurationRow(entry) { profile = entry }
        }
        SettingsRow("向量模型", appText(R.string.manage_embedding), R.drawable.ic_ai) { settingsPage = "向量模型" }

}
"记录" -> SettingsGroup {
RecordExportRow(export)
SettingsRow(appText(R.string.note_library), icon = R.drawable.ic_note) { settings = false; archivedLibrary = false; settingsPage = null }
SettingsRow(appText(R.string.archive_records), icon = R.drawable.ic_archive) { settings = false; archivedLibrary = true; settingsPage = null }

}
        }
    }

displayPage != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)), navigateBack)
        if (displayPage == "语音模型") Surface(shape = RoundedCornerShape(24.dp), color = settingsContainerColor()) {
            Column(Modifier.padding(16.dp)) { ModelDownloadCard(models, standalone = true) }
        } else com.locusable.cuip.ui.settings.EmbeddingModelCard()
    }

displaySettings -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(settingsScroll)
    .padding(padding),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(appText(R.string.settings), navigateBack)
    DataMigrationBanner {
        settingsPage = "向量模型"
    }
    SettingsGroup {
        SettingsRow("外观", appText(R.string.appearance_summary), icon = R.drawable.ic_appearance) { settingsPage = "外观" }
        SettingsRow("语音输入", appText(R.string.voice_summary), icon = R.drawable.ic_mic) { settingsPage = "语音输入" }
        SettingsRow("模型设置", appText(if (settingsAttention.models) R.string.settings_models_need_action else R.string.models_summary),
            icon = R.drawable.ic_ai) { settingsPage = "模型设置" }
SettingsRow("记录", appText(R.string.records_summary), icon = R.drawable.ic_note) { settingsPage = "记录" }
SettingsRow("权限", appText(if (permissionsNeedAction) R.string.settings_permissions_need_action else R.string.permissions_ready),
    icon = R.drawable.ic_nav_permission) { settingsPage = "权限" }
SettingsRow("关于", icon = R.drawable.ic_nav_profile) { settingsPage = "关于" }
    }
}

                else -> com.locusable.cuip.ui.library.NoteLibraryScreen(recordings, archivedLibrary, notificationRecordId,
                    padding, onArchive, navigateBack, onSetColor, onTargetHandled,
                    onOpenSettings = { settings = true; profile = null; settingsPage = null },
                    settingsNeedsAction = permissionsNeedAction || settingsAttention.models)
            }
            }
}

        }
    }
}

}
