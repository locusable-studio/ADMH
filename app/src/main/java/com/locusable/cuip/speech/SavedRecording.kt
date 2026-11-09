package com.locusable.cuip.speech

import java.io.File

internal const val RECORD_COLOR_COUNT = 12

private val reminderTitlePrefix = Regex("""^提醒用户[\s：:，,]*""")

internal fun normalizeReminderTitle(text: String): String = text.trim().replaceFirst(reminderTitlePrefix, "")

internal fun resolvedRecordColor(index: Int, category: String): Int = index.takeIf { it in 1..RECORD_COLOR_COUNT } ?: when (category) { "todo" -> 2; "item" -> 4; "ledger" -> 3; "measurement" -> 8; else -> 6 }

data class ItemLocation(val name: String, val location: String, val archived: Boolean = false, val symbol: String = "inventory_2")

data class SavedRecording(val id: String, val audio: File, val text: String, val createdAt: Long, val durationMillis: Int = 0, val category: String = "note", val aiState: String = "ready", val reminderText: String = "", val reminderAt: Long? = null, val reminderState: String = "none", val revision: Int = 0, val zoneId: String = java.time.ZoneId.systemDefault().id, val aiError: String = "", val items: List<ItemLocation> = emptyList(), val archived: Boolean = false, val colorIndex: Int = 6, val ledgerEntry: LedgerEntry? = null, val measurementEntry: MeasurementEntry? = null, val sourceId: String = id, val sourceText: String = text, val vectorEligible: Boolean = false) {
    val intakeComplete: Boolean get() = aiState == "ready"
    val reminderTitle: String get() = normalizeReminderTitle(reminderText)
    val displayText: String get() = text.ifBlank { "语音已保存，暂无识别文本" }
    val timeLabel: String get() = java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
}
