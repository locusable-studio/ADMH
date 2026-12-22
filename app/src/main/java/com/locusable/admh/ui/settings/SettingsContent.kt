package com.locusable.admh.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.settings.SettingsDestination.*
import com.locusable.admh.ui.theme.ThemePreference

@Composable
internal fun SettingsContent(
    displayProfile: AiProfile?, displayPage: String?,
    padding: PaddingValues,
    settingsScroll: ScrollState,
    onPage: (String) -> Unit, onProfile: (AiProfile) -> Unit, onCheckUpdate: (() -> Unit)? = null,
    clearConversationInProgress: Boolean,
    onClearConversation: suspend () -> Boolean,
    onAutomationEnabled: () -> Unit,
) {
    val context = LocalContext.current
    val destination = SettingsDestination.forRoute(displayPage)
    when {
        displayProfile != null -> SettingsPage(settingLabel(displayProfile.title), padding) {
            AiSettingsCard(displayProfile)
        }
        destination == PREFERENCES -> ConversationMemoryPage(padding)
        destination == VOICEPRINTS -> SpeakersScreen(padding) { onPage(SPEAKER_MODEL.route) }
        destination == VOCABULARY -> HighlightVocabularyPage(padding)
        destination == ABOUT -> AboutSettingsPage(padding, onCheckUpdate = onCheckUpdate)
        destination == TOKEN_USAGE -> TokenUsagePage(padding)
        displayPage != null -> SettingsPage(settingLabel(displayPage), padding) {
            when (destination) {
                RECORDING -> {
                    SettingsGroup(appText(R.string.j_recording_settings)) { CaptureOptions() }
                    SettingsGroup(appText(R.string.j_raw)) {
                        LowInformationFilterSetting()
                        AudioTagSetting()
                    }
                }
                CHAT -> {
                    SettingsGroup { ChatHapticsSetting() }
                    DangerZone(clearConversationInProgress, onClearConversation, onAutomationEnabled)
                }
                PERMISSIONS -> SetupPermissionsPage()
                APPEARANCE -> {
                    SettingsGroup(appText(R.string.theme_mode)) {
                        ThemeModeSetting()
                        if (android.os.Build.VERSION.SDK_INT >= 31) {
                            val dynamic by ThemePreference.state(context).collectAsState()
                            OptionSwitch(appText(R.string.dynamic_colors), appText(R.string.dynamic_colors_hint), dynamic) {
                                ThemePreference.setDynamic(context, it)
                            }
                        }
                    }
                    SettingsGroup { LanguageSetting() }
                }
                MODELS -> {
                    SettingsGroup(appText(R.string.j_service)) {
                        AiProfile.entries.forEach { profile ->
                            AiConfigurationRow(profile) { onProfile(profile) }
                        }
                    }
                    SettingsGroup(appText(R.string.j_devices)) {
                        for (model in listOf(SPEECH_MODEL, SPEAKER_MODEL, EMBEDDING_MODEL)) {
                            SettingsDestinationRow(model) { onPage(model.route) }
                        }
                    }
                }
                SPEECH_MODEL -> {
                    val models = remember(context) { SpeechModelStore.get(context) }
                    LocalModelSurface { ModelDownloadCard(models) }
                    SettingsGroup { VoiceOptions() }
                }
                SPEAKER_MODEL -> {
                    SpeakerModelCard()
                    SettingsGroup { SpeakerOptions() }
                }
                EMBEDDING_MODEL -> {
                    EmbeddingModelCard()
                    SettingsGroup { EmbeddingOptions(); SemanticSearchOptions() }
                }
                else -> Unit
            }
        }
        else -> SettingsPage(appText(R.string.settings), padding, settingsScroll) {
            SettingsGroup(appText(R.string.settings_records)) {
                SettingsDestinationRow(RECORDING) { onPage(RECORDING.route) }
                SettingsDestinationRow(VOICEPRINTS) { onPage(VOICEPRINTS.route) }
                SettingsDestinationRow(VOCABULARY) { onPage(VOCABULARY.route) }
            }
            SettingsGroup(appText(R.string.j_assistant)) {
                SettingsDestinationRow(PREFERENCES) { onPage(PREFERENCES.route) }
                SettingsDestinationRow(CHAT) { onPage(CHAT.route) }
                SettingsDestinationRow(MODELS) { onPage(MODELS.route) }
                SettingsDestinationRow(TOKEN_USAGE) { onPage(TOKEN_USAGE.route) }
            }
            SettingsGroup(appText(R.string.j_common)) {
                SettingsDestinationRow(APPEARANCE) { onPage(APPEARANCE.route) }
                SettingsDestinationRow(PERMISSIONS) { onPage(PERMISSIONS.route) }
                SettingsDestinationRow(ABOUT) { onPage(ABOUT.route) }
            }
        }
    }
}
