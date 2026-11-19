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
    when {
        displayProfile != null -> SettingsPage(settingLabel(displayProfile.title), padding) {
            AiSettingsCard(displayProfile)
        }
        displayPage == "声纹" -> SpeakersScreen(padding)
        displayPage == "自定义词汇" -> CustomVocabularyPage(padding)
        displayPage == "高亮词汇" -> CustomVocabularyPage(padding, highlight = true)
        displayPage == "关于" -> AboutSettingsPage(padding)
        displayPage != null -> SettingsPage(settingLabel(displayPage), padding) {
            when (displayPage) {
                "长期记忆" -> ConversationMemorySettings()
                "权限" -> SetupPermissionsPage()
                "功能设置" -> FeatureSettings(
                    onVocabulary = { onPage("自定义词汇") },
                    onHighlightVocabulary = { onPage("高亮词汇") },
                    onVoiceprint = { onPage("声纹") },
                )
                "外观" -> SettingsGroup {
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
                "模型设置" -> SettingsGroup {
                    AiProfile.entries.forEach { profile ->
                        AiConfigurationRow(profile) { onProfile(profile) }
                    }
                    SettingsRow(settingLabel("语音模型"), icon = R.drawable.ic_mic) { onPage("语音模型") }
                    SettingsRow(settingLabel("声纹模型"), icon = R.drawable.ic_mic) { onPage("声纹模型") }
                    SettingsRow(settingLabel("向量模型"), icon = R.drawable.ic_ai) { onPage("向量模型") }
                }
                "语音模型" -> {
                    LocalModelSurface { ModelDownloadCard(models, standalone = true) }
                    SettingsGroup { VoiceOptions(showAutoRecord = false) }
                }
                "声纹模型" -> {
                    SpeakerModelCard()
                    SettingsGroup { SpeakerOptions() }
                }
                else -> {
                    EmbeddingModelCard()
                    if (displayPage == "向量模型") SettingsGroup { EmbeddingOptions() }
                }
            }
        }
        displaySettings -> SettingsPage(appText(R.string.settings), padding, settingsScroll) {
            IndexingBanner { onPage("向量模型") }
            Text(appText(R.string.settings_preferences_section), style = MaterialTheme.typography.titleSmall)
            SettingsGroup {
                SettingsRow(settingLabel("功能设置"), appText(R.string.features_summary), icon = R.drawable.ic_settings) { onPage("功能设置") }
                SettingsRow(settingLabel("外观"), appText(R.string.appearance_summary), icon = R.drawable.ic_appearance) { onPage("外观") }
            }
            Text(appText(R.string.settings_assistant_models_section), style = MaterialTheme.typography.titleSmall)
            SettingsGroup {
                SettingsRow(settingLabel("长期记忆"), icon = R.drawable.ic_ai) { onPage("长期记忆") }
                SettingsRow(settingLabel("模型设置"), appText(R.string.models_summary), icon = R.drawable.ic_ai) { onPage("模型设置") }
            }
            Text(appText(R.string.settings_maintenance_section), style = MaterialTheme.typography.titleSmall)
            SettingsGroup {
                SettingsRow(settingLabel("权限"), appText(R.string.permissions_summary), icon = R.drawable.ic_nav_permission) { onPage("权限") }
                SettingsRow(settingLabel("关于"), icon = R.drawable.ic_nav_profile) { onPage("关于") }
            }
        }
    }
}
