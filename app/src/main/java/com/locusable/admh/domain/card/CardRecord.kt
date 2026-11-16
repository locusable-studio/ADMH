package com.locusable.admh.domain.card

import java.io.File

internal const val RECORD_COLOR_COUNT = 12

private val reminderTitlePrefix = Regex("""^提醒用户[\s：:，,]*""")

internal fun normalizeReminderTitle(text: String): String = text.trim().replaceFirst(reminderTitlePrefix, "")

internal fun resolvedRecordColor(index: Int, category: String): Int = index.takeIf { it in 1..RECORD_COLOR_COUNT } ?: when (category) { "todo" -> 1; "item" -> 4; "ledger" -> 3; "measurement" -> 7; else -> 6 }

data class ItemLocation(val name: String, val location: String, val archived: Boolean = false, val symbol: String = "inventory_2")

data class CardRecord(
    val id: String,
    val audio: File,
    val text: String,
    val createdAt: Long,
    val durationMillis: Int = 0,
    val category: String = "note",
    val aiState: String = "ready",
    val reminderText: String = "",
    val reminderAt: Long? = null,
    val reminderState: String = "none",
    val revision: Int = 0,
    val zoneId: String = java.time.ZoneId.systemDefault().id,
    val aiError: String = "",
    val items: List<ItemLocation> = emptyList(),
    val archived: Boolean = false,
    val colorIndex: Int = 6,
    val ledgerEntry: LedgerEntry? = null,
    val measurementEntry: MeasurementEntry? = null,
    val sourceId: String = id,
    val sourceText: String = text,
    val vectorEligible: Boolean = false,
    val harnessSessionId: String = "",
    val title: String = "",
    val tags: List<String> = emptyList(),
    val memorySources: List<String> = emptyList(),
    val suggestedReminderAt: Long? = null,
) {
    val intakeComplete: Boolean get() = aiState == "ready"
    val reminderTitle: String get() = normalizeReminderTitle(reminderText)
    val todoTitle: String get() = reminderTitle.ifBlank { title.ifBlank { text } }.trim()
    val todoCompleted: Boolean get() = reminderState in setOf("done", "completed")
    val todoTime: Long? get() = reminderAt?.takeIf { it > 0 } ?: suggestedReminderAt?.takeIf { it > 0 }
    val hasActiveReminder: Boolean get() = reminderAt != null && reminderAt > 0 && reminderState in setOf("scheduled", "delivered")

}
