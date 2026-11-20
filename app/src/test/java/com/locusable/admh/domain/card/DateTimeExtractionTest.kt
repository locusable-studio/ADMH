package com.locusable.admh.domain.card

import java.time.OffsetDateTime
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DateTimeExtractionTest {
    private fun millis(value: String) = OffsetDateTime.parse(value).toInstant().toEpochMilli()
    private fun draft(at: String?, phrase: String, complete: Boolean = true, confirm: Boolean = false) = JSONObject()
        .put("content", "给车加玻璃水").put("due_at", at ?: JSONObject.NULL)
        .put("time_complete", complete).put("needs_confirmation", confirm)
        .put("time_evidence", JSONObject().put("date", JSONArray())
            .put("time", JSONArray(listOf(phrase))).put("relative", JSONArray(listOf(phrase))))

    @Test fun sourceDayTimeWithoutExplicitDateCanBeComplete() {
        val due = "2026-11-18T21:00:00+08:00"
        val result = MemoryExtractionParser.parseExtraction(draft(due, "晚上9点").toString(),
            "晚上9点给车加玻璃水", millis("2026-11-18T16:00:00+08:00"))
        assertEquals(millis(due), result.dueAt)
        assertFalse(result.needsConfirmation)
        assertEquals("", result.repairIssue)
    }

    @Test fun pastTimeIsRejectedWithoutMovingItToTomorrow() {
        val result = MemoryExtractionParser.parseExtraction(draft("2026-11-18T21:00:00+08:00", "晚上9点").toString(),
            "晚上9点给车加玻璃水", millis("2026-11-18T22:00:00+08:00"))
        assertNull(result.dueAt)
        assertTrue(result.repairIssue.isNotBlank())
    }

    @Test fun nextDayAndCrossMidnightTimesUseSourceTimestamp() {
        listOf("明天早上8点" to "2026-11-19T08:00:00+08:00",
            "半小时后" to "2026-11-19T00:20:00+08:00").forEach { (phrase, due) ->
            val result = MemoryExtractionParser.parseExtraction(draft(due, phrase).toString(),
                phrase + "给车加玻璃水", millis("2026-11-18T23:50:00+08:00"))
            assertEquals(millis(due), result.dueAt)
            assertFalse(result.needsConfirmation)
        }
    }

    @Test fun incompleteTimeDoesNotBecomeScheduled() {
        val result = MemoryExtractionParser.parseExtraction(draft(null, "晚上", complete = false, confirm = true).toString(),
            "晚上给车加玻璃水", millis("2026-11-18T16:00:00+08:00"))
        assertNull(result.dueAt)
        assertTrue(result.needsConfirmation)
    }

    @Test fun implicitDateMustNotFabricateQuotedToday() {
        val result = MemoryExtractionParser.parseExtraction(draft("2026-11-18T21:00:00+08:00", "今天晚上9点").toString(),
            "晚上9点给车加玻璃水", millis("2026-11-18T16:00:00+08:00"))
        assertNull(result.dueAt)
        assertTrue(result.repairIssue.isNotBlank())
    }
}
