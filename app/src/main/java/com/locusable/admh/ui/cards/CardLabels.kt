package com.locusable.admh.ui.cards

import com.locusable.admh.domain.card.CardRecord

internal val CardRecord.displayText: String get() = text.ifBlank { "语音已保存，暂无识别文本" }
internal val CardRecord.timeLabel: String get() = java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))