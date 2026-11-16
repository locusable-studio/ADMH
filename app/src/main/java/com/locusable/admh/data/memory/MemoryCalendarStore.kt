package com.locusable.admh.data.memory

import android.content.Context
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.domain.memory.CalendarDayStatus
import com.locusable.admh.domain.memory.MemoryDay
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal object MemoryCalendarStore {
    suspend fun month(context: Context, month: YearMonth, zone: ZoneId, includeMemories: Boolean): Map<LocalDate, CalendarDayStatus> =
        HarnessStore.locked(context) { db ->
            val days = mutableMapOf<LocalDate, CalendarDayStatus>()
            if (includeMemories) {
                for (number in 1..month.lengthOfMonth()) {
                    val day = MemoryDay(month.atDay(number), zone)
                    db.rawQuery("SELECT 1 FROM ambient_memory WHERE started_at>=? AND started_at<? LIMIT 1",
                        arrayOf(day.start.toString(), day.end.toString())).use {
                        if (it.moveToFirst()) days[day.date] = CalendarDayStatus.CONTENT
                    }
                }
            }
            db.rawQuery("SELECT day FROM memory_day_summary WHERE day>=? AND day<? AND zone=? AND result IS NOT NULL",
                arrayOf(month.atDay(1).toString(), month.plusMonths(1).atDay(1).toString(), zone.id)).use {
                while (it.moveToNext()) days[LocalDate.parse(it.getString(0))] = CalendarDayStatus.SUMMARY
            }
            days
        }
}
