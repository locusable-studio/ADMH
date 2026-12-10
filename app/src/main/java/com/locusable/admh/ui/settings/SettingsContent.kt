package com.locusable.admh.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.settings.SettingsDestination.*
import com.locusable.admh.ui.theme.ThemePreference

@Composable
internal fun SettingsContent(
    displayProfile: AiProfile?, displayPage: String?, displaySettings: Boolean,
    padding: PaddingValues,
    settingsAttention: SettingsAttention, settingsScroll: ScrollState,
    onPage: (String) -> Unit, onProfile: (AiProfile) -> Unit, onCheckUpdate: (() -> Unit)? = null,
    clearConversationInProgress: Boolean,
    onClearConversation: suspend () -> Boolean,
) {
    val context = LocalContext.current
    val models = remember { SpeechModelStore.get(context) }
    val destination = SettingsDestination.forRoute(displayPage)
    when {
        displayProfile != null -> SettingsPage(settingLabel(displayProfile.title), padding) {
            AiSettingsCard(displayProfile)
        }
        destination == SPEAKERS -> SpeakersScreen(padding)
        destination == CUSTOM_VOCABULARY -> CustomVocabularyPage(padding)
        destination == HIGHLIGHT_VOCABULARY -> CustomVocabularyPage(padding, highlight = true)
        destination == ABOUT -> AboutSettingsPage(padding, onCheckUpdate = onCheckUpdate)
        destination == TOKEN_USAGE -> TokenUsagePage(padding)
        displayPage != null -> SettingsPage(settingLabel(displayPage), padding) {
            when (destination) {
                PERMISSIONS -> SetupPermissionsPage()
                VOCABULARY -> SettingsGroup {
                    SettingsDestinationRow(CUSTOM_VOCABULARY) { onPage(CUSTOM_VOCABULARY.route) }
                    SettingsDestinationRow(HIGHLIGHT_VOCABULARY) { onPage(HIGHLIGHT_VOCABULARY.route) }
                }
                VOICEPRINTS -> SettingsGroup {
                    OptionSwitch(appText(R.string.speaker_recognition), appText(R.string.speaker_recognition_hint),
                        rememberSpeakerRecognitionEnabled()) { SpeakerRecognitionPreferences.setEnabled(context, it) }
                    SettingsDestinationRow(SPEAKERS) { onPage(SPEAKERS.route) }
                }
                APPEARANCE -> SettingsGroup {
                    ThemeModeSetting()
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                        val dynamic by ThemePreference.state(context).collectAsState()
                        OptionSwitch(appText(R.string.dynamic_colors), "", dynamic) {
                            ThemePreference.setDynamic(context, it)
                        }
                    }
                }
                MODELS -> SettingsGroup {
                    AiProfile.entries.forEach { profile ->
                        AiConfigurationRow(profile) { onProfile(profile) }
                    }
                    for (model in listOf(SPEECH_MODEL, SPEAKER_MODEL, EMBEDDING_MODEL)) {
                        SettingsDestinationRow(model) { onPage(model.route) }
                    }
                }
                SPEECH_MODEL -> {
                    LocalModelSurface { ModelDownloadCard(models, standalone = true) }
                    SettingsGroup { VoiceOptions(showAutoRecord = false) }
                }
                SPEAKER_MODEL -> {
                    SpeakerModelCard()
                    SettingsGroup { SpeakerOptions() }
                }
                EMBEDDING_MODEL -> {
                    EmbeddingModelCard()
                    SettingsGroup { EmbeddingOptions() }
                }
                else -> EmbeddingModelCard()
            }
        }
        displaySettings -> SettingsPage(appText(R.string.settings), padding, settingsScroll) {
            IndexingBanner { onPage(EMBEDDING_MODEL.route) }
            SettingsGroup {
                for (destination in SettingsDestination.entries.filter { it.parent == null }) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
            }
            UsagePreferences()
            DangerZone(clearConversationInProgress, onClearConversation)
        }
    }
}
