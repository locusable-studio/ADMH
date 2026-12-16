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
) {
    val context = LocalContext.current
    val models = remember { SpeechModelStore.get(context) }
    val destination = SettingsDestination.forRoute(displayPage)
    when {
        displayProfile != null -> SettingsPage(settingLabel(displayProfile.title), padding) {
            AiSettingsCard(displayProfile)
        }
        destination == VOICEPRINTS -> SpeakersScreen(padding) { onPage(SPEAKER_MODEL.route) }
        destination == VOCABULARY -> CustomVocabularyPage(padding)
        destination == ABOUT -> AboutSettingsPage(padding, onCheckUpdate = onCheckUpdate)
        destination == TOKEN_USAGE -> TokenUsagePage(padding)
        displayPage == "danger" -> SettingsPage(appText(R.string.j_danger),padding) {
            DangerZone(clearConversationInProgress,onClearConversation)
        }
        displayPage != null -> SettingsPage(settingLabel(displayPage), padding) {
            when (destination) {
                PERMISSIONS -> SetupPermissionsPage()
                APPEARANCE -> {
                    com.locusable.admh.ui.components.Caption(appText(R.string.theme_mode))
                    SettingsGroup {
                        ThemeModeSetting()
                        if (android.os.Build.VERSION.SDK_INT >= 31) {
                            val dynamic by ThemePreference.state(context).collectAsState()
                            OptionSwitch(appText(R.string.dynamic_colors), "", dynamic) {
                                ThemePreference.setDynamic(context, it)
                            }
                        }
                    }
                    SettingsGroup { LanguageSetting() }
                }
                MODELS -> {
                    com.locusable.admh.ui.components.Caption(appText(R.string.j_service))
                    SettingsGroup {
                        AiProfile.entries.forEach { profile ->
                            AiConfigurationRow(profile) { onProfile(profile) }
                        }
                    }
                    com.locusable.admh.ui.components.Caption(appText(R.string.j_devices))
                    SettingsGroup {
                        for (model in listOf(SPEECH_MODEL, SPEAKER_MODEL, EMBEDDING_MODEL)) {
                            SettingsDestinationRow(model) { onPage(model.route) }
                        }
                    }
                }
                SPEECH_MODEL -> {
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
            var preferences by remember { mutableStateOf(false) }
            if (preferences) ConversationMemoryDialog { preferences=false }
            com.locusable.admh.ui.components.Caption(appText(R.string.j_common))
            SettingsGroup {
                for (destination in listOf(PERMISSIONS,APPEARANCE,VOCABULARY,VOICEPRINTS)) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
            }
            com.locusable.admh.ui.components.Caption(appText(R.string.j_recording_settings))
            SettingsGroup { CaptureOptions() }
            com.locusable.admh.ui.components.Caption(appText(R.string.j_assistant))
            SettingsGroup {
                SettingsRow(appText(R.string.long_term_memory),icon=R.drawable.ic_sliders_horizontal) { preferences=true }
                for (destination in listOf(MODELS,TOKEN_USAGE)) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
            }
            UsagePreferences()
            SettingsGroup {
                SettingsRow(appText(R.string.j_danger),icon=R.drawable.ic_shield_alert) { onPage("danger") }
                val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                SettingsRow(appText(ABOUT.title), version?.let { "ADMH $it" }, ABOUT.icon) { onPage(ABOUT.route) }
            }
        }
    }
}
