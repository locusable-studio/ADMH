package com.locusable.admh.ui.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.locusable.admh.R
import com.locusable.admh.appText

internal enum class SettingsDestination(
    val route: String,
    @StringRes val title: Int,
    @StringRes val summary: Int,
    @DrawableRes val icon: Int,
    val parent: SettingsDestination? = null,
) {
    APPEARANCE("外观", R.string.appearance, R.string.appearance_summary, R.drawable.ic_appearance),
    FEATURES("功能设置", R.string.feature_settings, R.string.features_summary, R.drawable.ic_settings),
    VOCABULARY("词汇", R.string.vocabulary_settings, R.string.vocabulary_settings_summary, R.drawable.symbol_book),
    VOICEPRINTS("声纹设置", R.string.voiceprint_settings, R.string.voiceprint_settings_summary, R.drawable.ic_nav_profile),
    LONG_TERM_MEMORY("长期记忆", R.string.long_term_memory, R.string.long_term_memory_settings_summary, R.drawable.ic_ai),
    MODELS("模型设置", R.string.models, R.string.models_summary, R.drawable.ic_ai),
    PERMISSIONS("权限", R.string.permissions, R.string.permissions_summary, R.drawable.ic_nav_permission),
    ABOUT("关于", R.string.about, R.string.about_settings_summary, R.drawable.ic_info),
    SPEAKERS("声纹", R.string.speakers, R.string.speaker_manage, R.drawable.ic_nav_profile, VOICEPRINTS),
    CUSTOM_VOCABULARY("自定义词汇", R.string.custom_vocabulary, R.string.custom_vocabulary_hint, R.drawable.ic_mic, VOCABULARY),
    HIGHLIGHT_VOCABULARY("高亮词汇", R.string.highlight_vocabulary, R.string.highlight_vocabulary_hint, R.drawable.ic_color_filter, VOCABULARY),
    SPEECH_MODEL("语音模型", R.string.speech_model, R.string.voice_summary, R.drawable.ic_mic, MODELS),
    SPEAKER_MODEL("声纹模型", R.string.speaker_model, R.string.speaker_model_settings_summary, R.drawable.ic_nav_profile, MODELS),
    EMBEDDING_MODEL("向量模型", R.string.embedding_model, R.string.embedding_model_settings_summary, R.drawable.ic_search, MODELS);

    companion object {
        fun forRoute(route: String?) = entries.firstOrNull { it.route == route }
    }
}

internal fun settingLabel(value: String): String = SettingsDestination.forRoute(value)?.let { appText(it.title) } ?: when (value) {
    "跟随系统" -> appText(R.string.system_language)
    "语音输入" -> appText(R.string.voice_input)
    "待办提醒" -> appText(R.string.reminders)
    "记录" -> appText(R.string.records)
    "设置" -> appText(R.string.settings)
    "通用模型" -> appText(R.string.general_model)
    "浅色" -> appText(R.string.light)
    "深色" -> appText(R.string.dark)
    "明天" -> appText(R.string.tomorrow)
    "收入" -> appText(R.string.income)
    "支出" -> appText(R.string.expense)
    else -> value
}
