package com.locusable.cuip.application.intake

import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardChange
import com.locusable.cuip.domain.card.ChangedValue
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal object OperationFeedback {
    fun describeAll(changes: List<CardChange>): List<String> = changes.map { describe(it) }.distinct()

    fun describe(change: CardChange, applied: Boolean = true): String = appText(
        if (applied) R.string.operation_changed_detail else R.string.operation_change_preview,
        change.label ?: appText(R.string.note), value(change.before), value(change.after))

    private fun value(value: ChangedValue): String = when (value) {
        is ChangedValue.Text -> value.value
        is ChangedValue.Time -> if (value.timestamp <= 0) appText(R.string.operation_value_unset) else
            Instant.ofEpochMilli(value.timestamp).atZone(ZoneId.of(value.zoneId))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
    }
}
