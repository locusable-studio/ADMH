package com.locusable.admh.ui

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
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.speech.*
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.assistant.ModelDownloadCard
import com.locusable.admh.ui.settings.AboutSettingsPage
import com.locusable.admh.ui.settings.AiConfigurationRow
import com.locusable.admh.ui.settings.DataMigrationBanner
import com.locusable.admh.ui.settings.MicrophonePermissionRow
import com.locusable.admh.ui.settings.PermissionStatusCard
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.settings.SettingsGroup
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsRow
import com.locusable.admh.ui.settings.ThemeModeCard
import com.locusable.admh.ui.settings.VoiceOptions
import com.locusable.admh.ui.settings.rememberMicrophoneAllowed
import com.locusable.admh.ui.settings.rememberSettingsAttention
import com.locusable.admh.ui.settings.settingLabel
import com.locusable.admh.ui.settings.settingsContainerColor
import com.locusable.admh.ui.theme.ThemePreference
import com.locusable.admh.ui.theme.Typography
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
    initialSettings: Boolean = false,
    onSetColor: (suspend (String, Int) -> Boolean)? = null,
    home: (@Composable (PaddingValues, () -> Unit, () -> Unit, (String) -> Unit) -> Unit)? = null,
) {
    var libraryRequested by rememberSaveable { mutableStateOf(false) }
    val homeState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    var settings by rememberSaveable { mutableStateOf(initialSettings) }

    var profile by rememberSaveable { mutableStateOf<AiProfile?>(null) }
    var speakerEdit by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsPage by rememberSaveable { mutableStateOf<String?>(null) }
    var microphoneAllowed by rememberMicrophoneAllowed()
    val permissionsNeedAction = !microphoneAllowed
    val settingsAttention = rememberSettingsAttention(microphoneAllowed,
        recordings.any { !it.archived && it.aiState == "awaiting_model" })
    val focusManager = LocalFocusManager.current
    val context = LocalContext.current
    val models = remember { SpeechModelStore.get(context) }
    val settingsScroll = rememberScrollState()
val detailOpen = settings || libraryRequested
val navigateBack: () -> Unit = {
    focusManager.clearFocus()
    when {
        profile != null -> profile = null
        settingsPage == "声纹" && speakerEdit != null -> speakerEdit = null
        !settings && libraryRequested -> {
            libraryRequested = false
        }
        settingsPage == "语音模型" -> settingsPage = "模型设置"
        settingsPage == "声纹模型" -> settingsPage = "模型设置"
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
MaterialTheme {
    SettingsScaffold(bottomBar = if (detailOpen) ({
        val title = when {
            settingsPage == "声纹" && speakerEdit != null -> appText(R.string.speakers)
            profile != null -> settingLabel("模型设置")
            settings && settingsPage == "语音模型" -> settingLabel("模型设置")
            settings && settingsPage == "声纹模型" -> settingLabel("模型设置")
            settings && settingsPage == "向量模型" -> settingLabel("模型设置")
            settings && settingsPage != null -> appText(R.string.settings)
            settings && libraryRequested -> appText(R.string.note_library)
            else -> appText(R.string.home)
        }
        com.locusable.admh.ui.settings.SettingsBottomBack(title, navigateBack)
    }) else null) { padding ->
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
androidx.compose.animation.Crossfade(targetState = Triple(settings, profile, settingsPage), animationSpec = androidx.compose.animation.core.tween(300), label = "settingsPage", modifier = Modifier.fillMaxSize().graphicsLayer { val progress = backProgress.value; scaleX = 1f - 0.08f * progress; scaleY = scaleX; translationX = (if (backFromLeft) 1 else -1) * 16.dp.toPx() * progress; shape = RoundedCornerShape(32.dp * progress); clip = progress > 0f }) { (displaySettings, displayProfile, displayPage) ->
Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
when {
    displayProfile != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(displayProfile.title))
        key(displayProfile) { com.locusable.admh.ui.settings.AiSettingsCard(displayProfile!!) }
    }
displayPage == "权限" -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
    .verticalScroll(rememberScrollState()).padding(padding),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(settingLabel("权限"))
if (!permissionsNeedAction) {
    Card(Modifier.fillMaxWidth(), shape = com.locusable.admh.ui.components.AppShapes.container, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(painterResource(R.drawable.ic_granted), null, Modifier.size(28.dp))
            Column {
                Text(appText(R.string.ready), style = MaterialTheme.typography.titleMedium)
                Text(appText(R.string.permissions_ready), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
Column(Modifier.fillMaxWidth().clip(com.locusable.admh.ui.components.AppShapes.container), verticalArrangement = Arrangement.spacedBy(4.dp)) {

    MicrophonePermissionRow(microphoneAllowed) { microphoneAllowed = it }
    PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.notification_permission), appText(R.string.notification_description), notificationsAllowed, onClick = onNotifications)
    if (android.os.Build.VERSION.SDK_INT >= 31)
        PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.exact_permission), appText(R.string.exact_description), exactAllowed, onClick = onExactAlarm)
    com.locusable.admh.ui.settings.BackgroundPermissionRows()
}
}
displayPage == "声纹" -> com.locusable.admh.ui.settings.SpeakersScreen(padding, speakerEdit) { speakerEdit = it }
displayPage == "关于" -> AboutSettingsPage(padding)
    displayPage in listOf("外观", "模型设置") -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)))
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
                com.locusable.admh.ui.components.AppSupportingText(appText(R.string.dynamic_description))
            }
            Switch(checked = dynamic, onCheckedChange = null)
        }
    }
}

}
"模型设置" -> SettingsGroup {

        AiProfile.entries.forEach { entry ->
            AiConfigurationRow(entry) { profile = entry }
        }
        val speechState by models.state.collectAsState()
        SettingsRow(settingLabel("语音模型"), if (speechState == ModelState.Ready) appText(R.string.speech_downloaded) else appText(R.string.manage_speech), R.drawable.ic_mic) { settingsPage = "语音模型" }
        SettingsRow(settingLabel("声纹模型"), appText(R.string.speaker_model_hint), R.drawable.ic_mic) { settingsPage = "声纹模型" }
        SettingsRow(settingLabel("向量模型"), appText(R.string.manage_embedding), R.drawable.ic_ai) { settingsPage = "向量模型" }

}
        }
    }

displayPage != null -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)))
        if (displayPage == "语音模型") Surface(shape = com.locusable.admh.ui.components.AppShapes.container, color = settingsContainerColor()) {
            Column(Modifier.padding(16.dp)) { ModelDownloadCard(models, standalone = true) }
        } else if (displayPage == "声纹模型") com.locusable.admh.ui.settings.SpeakerModelCard() else com.locusable.admh.ui.settings.EmbeddingModelCard()
        if (displayPage == "语音模型") SettingsGroup { VoiceOptions(showAutoRecord = false) }
    }

displaySettings -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(settingsScroll)
    .padding(padding),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(appText(R.string.settings))
    DataMigrationBanner {
        settingsPage = "向量模型"
    }
    SettingsGroup {
        SettingsRow(settingLabel("外观"), appText(R.string.appearance_summary), icon = R.drawable.ic_appearance) { settingsPage = "外观" }
        SettingsRow(settingLabel("模型设置"), appText(if (settingsAttention.models) R.string.settings_models_need_action else R.string.models_summary),
            icon = R.drawable.ic_ai) { settingsPage = "模型设置" }
SettingsRow(settingLabel("权限"), appText(if (permissionsNeedAction) R.string.settings_permissions_need_action else R.string.permissions_ready),
    icon = R.drawable.ic_nav_permission) { settingsPage = "权限" }
SettingsRow(settingLabel("声纹"), appText(R.string.speaker_manage), R.drawable.ic_mic) { settingsPage = "声纹" }
SettingsRow(settingLabel("关于"), icon = R.drawable.ic_nav_profile) { settingsPage = "关于" }
    }
}

                else -> if (home != null && !libraryRequested)
                    homeState.SaveableStateProvider("agent-home") {
                        home(padding, { settings = true; settingsPage = null }, { libraryRequested = true }, { page -> settings = true; settingsPage = page })
                    }
                else com.locusable.admh.ui.library.NoteLibraryScreen(recordings, false,
                    padding, onArchive, navigateBack, onSetColor,
                    onOpenSettings = { settings = true; profile = null; settingsPage = null },
                    showBack = home != null)
            }
            }
}

        }
    }
}

}
