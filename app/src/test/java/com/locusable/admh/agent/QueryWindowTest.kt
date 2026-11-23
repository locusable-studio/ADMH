package com.locusable.admh.agent

import com.locusable.admh.domain.query.QueryWindow
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QueryWindowTest {
    private fun at(value: String) = Instant.parse(value).toEpochMilli()
    private val now = at("2026-11-16T15:59:59Z")
    private val zone = "Asia/Shanghai"

    @Test fun todayAfterMidnightUsesNewTurnInsteadOfPreviousSearch() {
        val midnight = at("2026-11-16T16:00:00Z")
        val previous = QueryWindow.default(midnight - 1, zone)
        val today = QueryWindow.resolve(JSONObject().put("time_scope", "today"), midnight, zone, previous, previous)
        assertEquals(midnight, today.after)
        assertEquals(midnight + 1, today.before)
    }

    @Test fun paginationAndFollowupPreserveWindowButNewQuestionResets() {
        val explicit = QueryWindow.resolve(JSONObject().put("after", 100).put("before", 200), now, zone)
        assertEquals(explicit, QueryWindow.resolve(JSONObject(), now + 60_000, zone, explicit))
        assertEquals(100L, QueryWindow.resolve(JSONObject().put("time_scope", "inherit"), now, zone, previous = explicit).after)
        assertEquals(QueryWindow.default(now, zone), QueryWindow.resolve(JSONObject().put("time_scope", "default"), now, zone, explicit, explicit))
        assertThrows(IllegalArgumentException::class.java) { QueryWindow.resolve(JSONObject().put("after", 100), now, zone) }
        assertThrows(IllegalArgumentException::class.java) { QueryWindow.resolve(JSONObject().put("time_scope", "inherit"), now, zone) }
        assertThrows(IllegalArgumentException::class.java) { QueryWindow.resolve(JSONObject().put("after", 200).put("before", 100), now, zone) }
    }

}
