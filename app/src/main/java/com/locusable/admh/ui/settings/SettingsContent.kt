package com.locusable.admh.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.appText
import com.locusable.admh.speech.SpeechModelStore
import com.locusable.admh.ui.settings.SettingsDestination.*
import com.locusable.admh.ui.theme.ThemePreference

@Composable
internal fun SettingsContent(
    displayProfile: AiProfile?, displayPage: String?, displaySettings: Boolean,
    padding: PaddingValues,
    settingsAttention: SettingsAttention, settingsScroll: ScrollState,
    onPage: (String) -> Unit, onProfile: (AiProfile) -> Unit,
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
        destination == ABOUT -> AboutSettingsPage(padding)
        displayPage != null -> SettingsPage(settingLabel(displayPage), padding) {
            when (destination) {
                LONG_TERM_MEMORY -> ConversationMemorySettings()
                PERMISSIONS -> SetupPermissionsPage()
                RECORDING -> RecordingSettings { onPage(SPEAKERS.route) }
                MEMORY_DISPLAY -> MemoryDisplaySettings()
                VOCABULARY -> SettingsGroup {
                    SettingsDestinationRow(CUSTOM_VOCABULARY) { onPage(CUSTOM_VOCABULARY.route) }
                    SettingsDestinationRow(HIGHLIGHT_VOCABULARY) { onPage(HIGHLIGHT_VOCABULARY.route) }
                }
                ASSISTANT -> AssistantSettings { onPage(LONG_TERM_MEMORY.route) }
                APPEARANCE -> SettingsGroup {
                    ThemeModeCard()
                    if (android.os.Build.VERSION.SDK_INT >= 31) {
                        val dynamic by ThemePreference.state(context).collectAsState()
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = settingsContainerColor()),
                        ) {
                            Row(
                                Modifier.fillMaxWidth().toggleable(value = dynamic, role = Role.Switch,
                                    onValueChange = { ThemePreference.setDynamic(context, it) }).padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(appText(R.string.dynamic_colors), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                Switch(checked = dynamic, onCheckedChange = null)
                            }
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
            Text(appText(R.string.settings_recording_memory_section), style = MaterialTheme.typography.titleSmall)
            SettingsGroup {
                for (destination in listOf(RECORDING, MEMORY_DISPLAY, VOCABULARY)) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
            }
            Text(appText(R.string.settings_assistant_models_section), style = MaterialTheme.typography.titleSmall)
            SettingsGroup {
                for (destination in listOf(ASSISTANT, MODELS)) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
            }
            Text(appText(R.string.settings_maintenance_section), style = MaterialTheme.typography.titleSmall)
            SettingsGroup {
                for (destination in listOf(APPEARANCE, PERMISSIONS, ABOUT)) {
                    SettingsDestinationRow(destination) { onPage(destination.route) }
                }
            }
        }
    }
}
