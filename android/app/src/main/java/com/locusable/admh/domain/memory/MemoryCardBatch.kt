package com.locusable.admh.domain.memory

import java.time.Instant
import java.time.ZoneId

internal object MemoryCardBatch {
    const val MAX_ROWS = SUMMARY_BATCH_MAX_ROWS
    const val MAX_CHARACTERS = SUMMARY_BATCH_MAX_CHARACTERS

    fun day(at: Long, zone: ZoneId = ZoneId.systemDefault()) = MemoryDay(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(), zone)

    fun select(rows: List<MemorySegment>, zone: ZoneId = ZoneId.systemDefault()): List<MemorySegment> {
        if (rows.isEmpty()) return emptyList()
        val day = day(rows.first().startedAt, zone)
        val selected = mutableListOf<MemorySegment>()
        var characters = 0
        for (row in rows) {
            if (!day.contains(row.startedAt) || selected.size == MAX_ROWS ||
                (selected.isNotEmpty() && characters + row.text.length > MAX_CHARACTERS)) break
            selected += row
            characters += row.text.length
        }
        return selected
    }

    fun requireSameDay(createdAt: Long, sourceTimes: List<Long>, zone: ZoneId = ZoneId.systemDefault()) {
        require(sourceTimes.isNotEmpty() && sourceTimes.all { day(createdAt, zone).contains(it) }) {
            "自动更新只能使用卡片当天的原始记忆"
        }
    }
}
