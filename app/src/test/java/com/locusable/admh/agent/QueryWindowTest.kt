package com.locusable.admh.agent

import com.locusable.admh.application.conversation.ChatAgentProtocol
import com.locusable.admh.domain.query.QueryWindow
import com.locusable.admh.tools.JsonSchema
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class QueryWindowTest {
    private fun at(value: String) = Instant.parse(value).toEpochMilli()
    private val now = at("2026-11-16T15:59:59Z")
    private val zone = "Asia/Shanghai"

    @Test fun defaultUsesCalendarYesterdayAndIncludesQuestionInstant() {
        val range = QueryWindow.default(now, zone)
        assertEquals(at("2026-11-14T16:00:00Z"), range.after)
        assertTrue(range.contains(now))
        assertFalse(range.contains(now + 1))
        assertFalse(range.contains(range.after - 1))
        assertTrue(range.contains(range.after))
    }

    @Test fun calendarBoundariesRespectDaylightSaving() {
        val range = QueryWindow.default(at("2026-11-02T06:00:00Z"), "America/New_York")
        assertEquals(at("2026-11-01T04:00:00Z"), range.after)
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

    @Test fun journalRestoresCurrentScopeOnlyAfterLatestUserInput() {
        val range = QueryWindow(100, 200, zone, "explicit")
        val events = JSONArray().put(JSONObject().put("role", "user").put("at", now))
            .put(AgentTranscript.toolResult("search", "search_memory", JSONObject().put("status", "ok").put("query_range", range.json())))
        assertEquals(range, QueryWindow.history(events, 0).second)
        events.put(JSONObject().put("role", "user").put("at", now + 60_000))
        val (turnAt, current, previous) = QueryWindow.history(events, 0)
        assertEquals(now + 60_000, turnAt)
        assertNull(current)
        assertEquals(range, previous)
    }

    @Test fun detailKeepsOutsideContextAndLabelsItsTime() {
        val range = QueryWindow(100, 200, zone, "explicit")
        val result = QueryWindow.annotate(JSONObject().put("memories", JSONArray()
            .put(JSONObject().put("started_at", 90).put("ended_at", 150))
            .put(JSONObject().put("started_at", 120).put("ended_at", 160))), range)
        val rows = result.getJSONArray("memories")
        assertEquals(2, rows.length())
        assertTrue(rows.getJSONObject(0).getBoolean("outside_query_range"))
        assertFalse(rows.getJSONObject(1).getBoolean("outside_query_range"))
        assertTrue(rows.getJSONObject(0).getString("started_at_local").endsWith("+08:00"))
    }
    @Test fun allSearchToolsExposeTimeScopeButContextNeighborsRemainCounts() {
        val schemas = com.locusable.admh.application.conversation.ChatAgentProtocol.schemas()
        for (name in QueryWindow.searchTools) {
            val schema = schemas.getValue(name)
            assertTrue(schema.getJSONObject("properties").has("time_scope"))
            com.locusable.admh.tools.JsonSchema.validate(name, schema,
                JSONObject().apply {
                    if (name.startsWith("search_")) put("query", "")
                    put("time_scope", "explicit").put("after", 100).put("before", 200)
                }, "arguments")
        }
        assertFalse(schemas.getValue("read_memory_context").getJSONObject("properties").has("time_scope"))
    }

    @Test fun vagueDaysAndWeeksIncludeTodayAndUseThreeUnits() {
        val days = QueryWindow.resolve(JSONObject().put("time_scope", "recent_days"), now, zone)
        val weeks = QueryWindow.resolve(JSONObject().put("time_scope", "recent_weeks"), now, zone)
        assertEquals(at("2026-11-13T16:00:00Z"), days.after)
        assertEquals(at("2026-10-26T16:00:00Z"), weeks.after)
        assertEquals(now + 1, days.before)
        assertEquals(now + 1, weeks.before)
        val one = QueryWindow.resolve(JSONObject().put("time_scope", "recent_days").put("count", 1), now, zone)
        assertEquals(at("2026-11-15T16:00:00Z"), one.after)
        val twoWeeks = QueryWindow.resolve(JSONObject().put("time_scope", "recent_weeks").put("count", 2), now, zone)
        assertEquals(at("2026-11-02T16:00:00Z"), twoWeeks.after)
    }

    @Test fun calendarWeeksStartMondayAndLastWeekExcludesCurrentMonday() {
        val week = QueryWindow.resolve(JSONObject().put("time_scope", "this_week"), now, zone)
        val previous = QueryWindow.resolve(JSONObject().put("time_scope", "last_week"), now, zone)
        assertEquals(at("2026-11-15T16:00:00Z"), week.after)
        assertEquals(at("2026-11-08T16:00:00Z"), previous.after)
        assertEquals(week.after, previous.before)
        assertFalse(previous.contains(week.after))
        val newYear = QueryWindow.resolve(JSONObject().put("time_scope", "this_week"), at("2027-01-01T12:00:00Z"), zone)
        assertEquals(at("2026-12-27T16:00:00Z"), newYear.after)
        val dst = QueryWindow.resolve(JSONObject().put("time_scope", "last_week"), at("2026-11-02T12:00:00Z"), "America/New_York")
        assertEquals(169L * 60 * 60 * 1000, dst.before - dst.after)
    }

    @Test fun relativeRangesRejectConflictingBoundsAndInvalidCounts() {
        for (count in listOf(0, -1, 100_001)) assertThrows(IllegalArgumentException::class.java) {
            QueryWindow.resolve(JSONObject().put("time_scope", "recent_days").put("count", count), now, zone)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QueryWindow.resolve(JSONObject().put("time_scope", "recent_weeks").put("after", 100), now, zone)
        }
        assertThrows(IllegalArgumentException::class.java) {
            QueryWindow.resolve(JSONObject().put("time_scope", "last_week").put("count", 2), now, zone)
        }
    }

}
