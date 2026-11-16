package com.locusable.admh.ui.settings

import com.locusable.admh.R
import com.locusable.admh.appText

internal fun settingLabel(value: String): String = when (value) {
    "跟随系统" -> appText(R.string.system_language)
    "外观" -> appText(R.string.appearance)
    "语音输入" -> appText(R.string.voice_input)
    "功能设置" -> appText(R.string.feature_settings)
    "模型设置" -> appText(R.string.models)
    "待办提醒" -> appText(R.string.reminders)
    "记录" -> appText(R.string.records)
    "权限" -> appText(R.string.permissions)
    "关于" -> appText(R.string.about)
    "设置" -> appText(R.string.settings)
    "语音模型" -> appText(R.string.speech_model)
    "声纹" -> appText(R.string.speakers)
    "声纹模型" -> appText(R.string.speaker_model)
    "向量模型" -> appText(R.string.embedding_model)
    "通用模型" -> appText(R.string.general_model)
    "浅色" -> appText(R.string.light)
    "深色" -> appText(R.string.dark)
    "明天" -> appText(R.string.tomorrow)
    "收入" -> appText(R.string.income)
    "支出" -> appText(R.string.expense)
    "玫瑰" -> appText(R.string.color_0)
    "杏色" -> appText(R.string.color_1)
    "麦黄" -> appText(R.string.color_2)
    "鼠尾草" -> appText(R.string.color_3)
    "青绿" -> appText(R.string.color_4)
    "雾蓝" -> appText(R.string.color_5)
    "薰衣草" -> appText(R.string.color_6)
    "珊瑚" -> appText(R.string.color_7)
    "湖蓝" -> appText(R.string.color_8)
    "丁香" -> appText(R.string.color_9)
    "砂岩" -> appText(R.string.color_10)
    "石墨" -> appText(R.string.color_11)
    else -> value
}
