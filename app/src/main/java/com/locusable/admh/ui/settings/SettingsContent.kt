package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.speech.*
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.settings.ModelDownloadCard
import com.locusable.admh.ui.settings.AboutSettingsPage
import com.locusable.admh.ui.settings.AiConfigurationRow
import com.locusable.admh.ui.settings.DataMigrationBanner
import com.locusable.admh.ui.settings.MicrophonePermissionRow
import com.locusable.admh.ui.settings.PermissionStatusCard
import com.locusable.admh.ui.settings.SettingsGroup
import com.locusable.admh.ui.settings.SettingsPageTitle
import com.locusable.admh.ui.settings.SettingsRow
import com.locusable.admh.ui.settings.ThemeModeCard
import com.locusable.admh.ui.settings.VoiceOptions
import com.locusable.admh.ui.settings.settingLabel
import com.locusable.admh.ui.settings.settingsContainerColor
import com.locusable.admh.ui.theme.ThemePreference
@Composable
internal fun SettingsContent(
    displayProfile: AiProfile?, displayPage: String?, displaySettings: Boolean,
    padding: PaddingValues, microphoneAllowed: Boolean, onMicrophoneAllowed: (Boolean) -> Unit,
    notificationsAllowed: Boolean, exactAllowed: Boolean,
    onNotifications: () -> Unit, onExactAlarm: () -> Unit,
    speakerEdit: String?, onSpeakerEdit: (String?) -> Unit,
    settingsAttention: SettingsAttention, settingsScroll: androidx.compose.foundation.ScrollState,
    onPage: (String) -> Unit, onProfile: (AiProfile) -> Unit,
) {
    val context = LocalContext.current
    val models = remember { SpeechModelStore.get(context) }
    val permissionsNeedAction = !microphoneAllowed || !rememberBatteryExemption()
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
                Text(appText(R.string.ready), style = MaterialTheme.typography.bodyMedium)
                Text(appText(R.string.permissions_ready), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}
Column(Modifier.fillMaxWidth().clip(com.locusable.admh.ui.components.AppShapes.container), verticalArrangement = Arrangement.spacedBy(4.dp)) {

    MicrophonePermissionRow(microphoneAllowed) { onMicrophoneAllowed(it) }
    PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.notification_permission), appText(R.string.notification_description), notificationsAllowed, onClick = onNotifications)
    if (android.os.Build.VERSION.SDK_INT >= 31)
        PermissionStatusCard(R.drawable.ic_reminder, appText(R.string.exact_permission), appText(R.string.exact_description), exactAllowed, onClick = onExactAlarm)
    com.locusable.admh.ui.settings.BackgroundPermissionRows()
}
}
displayPage == "声纹" -> com.locusable.admh.ui.settings.SpeakersScreen(padding, speakerEdit) { onSpeakerEdit(it) }
displayPage == "自定义词汇" -> CustomVocabularyPage(padding)
displayPage == "关于" -> AboutSettingsPage(padding)
    displayPage in listOf("外观", "模型设置", "功能设置") -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()
        .verticalScroll(rememberScrollState()).padding(padding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SettingsPageTitle(settingLabel(checkNotNull(displayPage)))
        when (displayPage) {
"功能设置" -> com.locusable.admh.ui.settings.FeatureSettings { onPage("自定义词汇") }
"外观" -> SettingsGroup {
ThemeModeCard()
        if (android.os.Build.VERSION.SDK_INT >= 31) {
    val dynamic by ThemePreference.state(context).collectAsState()
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().toggleable(value = dynamic, role = Role.Switch,
            onValueChange = { ThemePreference.setDynamic(context, it) }).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(appText(R.string.dynamic_colors), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
            }
            Switch(checked = dynamic, onCheckedChange = null)
        }
    }
}

}
"模型设置" -> SettingsGroup {

        SettingsRow(settingLabel("语音模型"), icon = R.drawable.ic_mic) { onPage("语音模型") }
        SettingsRow(settingLabel("向量模型"), icon = R.drawable.ic_ai) { onPage("向量模型") }
        SettingsRow(settingLabel("声纹模型"), icon = R.drawable.ic_mic) { onPage("声纹模型") }
        AiProfile.entries.forEach { entry ->
            AiConfigurationRow(entry) { onProfile(entry) }
        }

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
        if (displayPage == "声纹模型") SettingsGroup { SpeakerOptions() }
        if (displayPage == "向量模型") SettingsGroup { EmbeddingOptions() }
    }

displaySettings -> Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(settingsScroll)
    .padding(padding),
    verticalArrangement = Arrangement.spacedBy(12.dp)) {
    SettingsPageTitle(appText(R.string.settings))
    DataMigrationBanner {
        onPage("向量模型")
    }
    SettingsGroup {
        SettingsRow(settingLabel("功能设置"), appText(R.string.features_summary), icon = R.drawable.ic_settings) { onPage("功能设置") }
        SettingsRow(settingLabel("外观"), appText(R.string.appearance_summary), icon = R.drawable.ic_appearance) { onPage("外观") }
        SettingsRow(settingLabel("模型设置"), appText(R.string.models_summary),
            icon = R.drawable.ic_ai) { onPage("模型设置") }
SettingsRow(settingLabel("权限"), appText(R.string.permissions_summary),
    icon = R.drawable.ic_nav_permission) { onPage("权限") }
SettingsRow(settingLabel("声纹"), appText(R.string.speaker_manage), R.drawable.ic_mic) { onPage("声纹") }
SettingsRow(settingLabel("关于"), icon = R.drawable.ic_nav_profile) { onPage("关于") }
    }
}

    }
}
