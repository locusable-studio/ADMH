package com.locusable.admh.ui.settings

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.locusable.admh.R
import com.locusable.admh.appText

internal enum class SettingsDestination(
    val route: String,
    @StringRes val title: Int,
    @DrawableRes val icon: Int,
    @StringRes val summary: Int? = null,
) {
    RECORDING("录音与原文", R.string.settings_section_recording, R.drawable.ic_audio_lines),
    PREFERENCES("整理偏好", R.string.long_term_memory, R.drawable.ic_sliders_horizontal),
    CHAT("danger", R.string.chat_settings, R.drawable.ic_chat),
    APPEARANCE("外观", R.string.settings_section_appearance, R.drawable.ic_appearance),
    VOCABULARY("词汇", R.string.highlight_vocabulary, R.drawable.ic_book_a),
    VOICEPRINTS("声纹设置", R.string.speakers, R.drawable.ic_nav_profile),
    MODELS("模型设置", R.string.models, R.drawable.ic_boxes),
    TOKEN_USAGE("Token 用量", R.string.token_usage, R.drawable.ic_ledger),
    PERMISSIONS("权限", R.string.permissions, R.drawable.ic_nav_permission),
    ABOUT("关于", R.string.about, R.drawable.ic_info),
    SPEECH_MODEL("语音模型", R.string.speech_model, R.drawable.ic_audio_lines, R.string.voice_summary),
    SPEAKER_MODEL("声纹模型", R.string.speaker_model, R.drawable.ic_nav_profile, R.string.speaker_model_settings_summary),
    EMBEDDING_MODEL("向量模型", R.string.embedding_model, R.drawable.ic_scan_search, R.string.embedding_model_settings_summary);

    companion object {
        fun forRoute(route: String?) = entries.firstOrNull { it.route == route }
    }
}

internal fun settingLabel(value: String): String = SettingsDestination.forRoute(value)?.let { appText(it.title) } ?: when (value) {
    "通用模型" -> appText(R.string.general_model)
    "浅色" -> appText(R.string.light)
    "深色" -> appText(R.string.dark)
    else -> value
}
