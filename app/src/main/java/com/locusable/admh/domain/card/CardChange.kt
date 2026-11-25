package com.locusable.admh.domain.card

internal sealed interface ChangedValue {
    data class Text(val value: String) : ChangedValue
    data class Time(val timestamp: Long, val zoneId: String) : ChangedValue
}

internal data class CardChange(val label: String?, val before: ChangedValue, val after: ChangedValue)
