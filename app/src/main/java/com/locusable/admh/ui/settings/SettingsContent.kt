package com.locusable.admh.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppSupportingText
import com.locusable.admh.ui.components.Caption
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
                    Caption(appText(R.string.theme_mode))
                    ThemeModeSetting()
                    AppSupportingText(appText(R.string.theme_mode_hint),
                        Modifier.padding(start = 4.dp, top = 6.dp))
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                        Caption(appText(R.string.appearance_colors))
                        SettingsGroup {
                            val dynamic by ThemePreference.state(context).collectAsState()
                            OptionSwitch(appText(R.string.dynamic_colors), appText(R.string.dynamic_colors_hint), dynamic) {
                                ThemePreference.setDynamic(context, it)
                            }
                        }
                    }
                    Caption(appText(R.string.settings_section_language))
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
            Caption(appText(R.string.settings_section_recording))
            SettingsGroup {
                LowInformationFilterSetting()
                CaptureOptions()
                AudioTagSetting()
                SettingsDestinationRow(PERMISSIONS) { onPage(PERMISSIONS.route) }
                SettingsDestinationRow(VOICEPRINTS) { onPage(VOICEPRINTS.route) }
            }
            Caption(appText(R.string.settings_section_assistant))
            SettingsGroup {
                SettingsRow(appText(R.string.long_term_memory),icon=R.drawable.ic_sliders_horizontal) { preferences=true }
                for (destination in listOf(MODELS,TOKEN_USAGE)) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
                ChatHapticsSetting()
            }
            Caption(appText(R.string.settings_section_appearance))
            SettingsGroup {
                SettingsDestinationRow(APPEARANCE) { onPage(APPEARANCE.route) }
                SettingsDestinationRow(VOCABULARY) { onPage(VOCABULARY.route) }
            }
            Caption(appText(R.string.settings_section_data))
            SettingsGroup {
                SettingsRow(appText(R.string.j_danger),icon=R.drawable.ic_shield_alert) { onPage("danger") }
                val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                SettingsRow(appText(ABOUT.title), version?.let { "ADMH $it" }, ABOUT.icon) { onPage(ABOUT.route) }
            }
        }
    }
}
