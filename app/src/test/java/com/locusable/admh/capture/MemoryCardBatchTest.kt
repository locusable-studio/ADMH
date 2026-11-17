package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryCardBatch
import com.locusable.admh.domain.memory.MemorySegment
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class MemoryCardBatchTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun at(value: String) = Instant.parse(value).toEpochMilli()
    private fun row(id: String, time: String, text: String = "内容") =
        MemorySegment(id, "session", at(time), at(time) + 1000, text)

    @Test fun midnightSplitsSourceDaysEvenWhenProcessedTogether() {
        val rows = listOf(row("a", "2026-11-16T15:59:00Z"), row("b", "2026-11-16T16:00:00Z"))
        assertEquals(listOf("a"), MemoryCardBatch.select(rows, zone).map { it.id })
        assertEquals(listOf("b"), MemoryCardBatch.select(rows.drop(1), zone).map { it.id })
    }

    @Test fun enforcesRowAndCharacterBudgets() {
        val rows = (1..120).map { row("$it", "2026-11-16T12:00:00Z") }
        assertEquals(100, MemoryCardBatch.select(rows, zone).size)
        assertEquals(2, MemoryCardBatch.select(rows.map { it.copy(text = "文".repeat(8000)) }, zone).size)
    }

    @Test fun updateRejectsNextDayAndAllowsSameSourceDay() {
        val created = at("2026-11-16T12:00:00Z")
        MemoryCardBatch.requireSameDay(created, listOf(at("2026-11-16T15:59:00Z")), zone)
        assertThrows(IllegalArgumentException::class.java) {
            MemoryCardBatch.requireSameDay(created, listOf(at("2026-11-16T16:00:00Z")), zone)
        }
    }

    @Test fun usesCalendarDayAcrossDaylightSavingChange() {
        val ny = ZoneId.of("America/New_York")
        MemoryCardBatch.requireSameDay(at("2026-11-01T04:30:00Z"), listOf(at("2026-11-02T04:30:00Z")), ny)
        assertThrows(IllegalArgumentException::class.java) {
            MemoryCardBatch.requireSameDay(at("2026-11-01T04:30:00Z"), listOf(at("2026-11-02T05:00:00Z")), ny)
        }
    }
}
