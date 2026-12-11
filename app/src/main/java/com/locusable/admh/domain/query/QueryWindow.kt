package com.locusable.admh.domain.query

import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal data class QueryWindow(val after: Long, val before: Long, val zone: String, val basis: String) {
    init { require(after >= 0 && before > after) { "时间范围必须满足 0 <= after < before" }; ZoneId.of(zone) }
    fun json(): JSONObject = JSONObject().put("after", after).put("before", before).put("timezone", zone)
        .put("basis", basis).put("start", format(after)).put("end_exclusive", format(before))
    fun format(time: Long): String = Instant.ofEpochMilli(time).atZone(ZoneId.of(zone)).toOffsetDateTime().toString()
    fun contains(time: Long): Boolean = time >= after && time < before

    companion object {
        val searchTools = setOf("search_memory", "search_topics", "search_notes", "memory_overview", "list_changes", "recall_conversation")
        fun default(now: Long, zone: String): QueryWindow = QueryWindow(
            Instant.ofEpochMilli(now).atZone(ZoneId.of(zone)).toLocalDate().minusDays(1)
                .atStartOfDay(ZoneId.of(zone)).toInstant().toEpochMilli(), now + 1, zone, "default")

        fun resolve(args: JSONObject, now: Long, zone: String, current: QueryWindow? = null, previous: QueryWindow? = null): QueryWindow {
            val mode = args.optString("time_scope", if (args.has("after") || args.has("before")) "explicit" else "current")
            val relative = mode in setOf("today", "recent_days", "recent_weeks", "this_week", "last_week")
            require(!args.has("count") || mode in setOf("all", "recent_days", "recent_weeks")) { "count仅用于recent_days/recent_weeks" }
            if (relative) {
                require(!args.has("after") && !args.has("before")) { "相对时间不能同时指定after/before" }
                val timezone = ZoneId.of(zone)
                val today = Instant.ofEpochMilli(now).atZone(timezone).toLocalDate()
                val monday = today.minusDays(today.dayOfWeek.value.toLong() - 1)
                val start = when (mode) {
                    "today" -> today
                    "this_week" -> monday
                    "last_week" -> monday.minusWeeks(1)
                    else -> {
                        val count = args.optLong("count", 3)
                        require(count in 1..100_000) { "count必须为1至100000的正整数" }
                        today.minusDays(count * (if (mode == "recent_weeks") 7 else 1) - 1)
                    }
                }
                val end = if (mode == "last_week") monday.atStartOfDay(timezone).toInstant().toEpochMilli() else now + 1
                return QueryWindow(maxOf(0, start.atStartOfDay(timezone).toInstant().toEpochMilli()), end, zone, mode)
            }
            return when (mode) {

                "default" -> { require(!args.has("after") && !args.has("before")); default(now, zone) }
                "current" -> current ?: default(now, zone)
                "inherit" -> { require(!args.has("after") && !args.has("before")); requireNotNull(previous) { "没有可继承的查询范围" }.copy(zone = zone, basis = "inherit") }
                "all" -> { require(!args.has("after") && !args.has("before")); QueryWindow(0, now + 1, zone, "all") }
                "explicit" -> {
                    require(args.has("after") && args.has("before")) { "指定时间须同时提供 after 和 before" }
                    QueryWindow(args.getLong("after"), args.getLong("before"), zone, "explicit")
                }
                else -> error("未知 time_scope")
            }
        }

        fun fromJson(value: JSONObject): QueryWindow = QueryWindow(value.getLong("after"), value.getLong("before"), value.getString("timezone"), value.getString("basis"))

        fun history(events: JSONArray, fallbackNow: Long, previousWindow: QueryWindow? = null): Triple<Long, QueryWindow?, QueryWindow?> {
            var now = fallbackNow
            var current: QueryWindow? = null
            var previous = previousWindow
            for (index in 0 until events.length()) {
                val event = events.getJSONObject(index)
                if (event.optString("role") == "user" && event.optJSONObject("clarificationAnswer") == null) {
                    previous = current ?: previous
                    current = null
                    now = event.optLong("at", fallbackNow)
                } else if (event.optString("role") == "tool" && event.optString("tool") in searchTools) {
                    val result = runCatching { JSONObject(event.getString("content")) }.getOrNull()
                    if (result?.optString("status") == "ok" && !result.has("event_position")) result.optJSONObject("query_range")?.let { current = fromJson(it) }
                }
            }
            return Triple(now, current, previous)
        }

        fun annotate(value: JSONObject, range: QueryWindow): JSONObject {
            value.put("query_range", range.json())
            fun visit(item: Any?) {
                when (item) {
                    is JSONArray -> for (i in 0 until item.length()) visit(item.get(i))
                    is JSONObject -> {
                        val keys = item.keys().asSequence().toList()
                        for (key in keys) {
                            if (key == "query_range" || key == "structured") continue
                            val child = item.opt(key)
                            if (key in setOf("started_at", "ended_at", "created_at", "updated_at", "at", "first_at", "last_at") && child is Number) {
                                item.put("${key}_local", range.format(child.toLong()))
                            } else visit(child)
                        }
                        val start = listOf("started_at", "created_at", "at").firstOrNull { item.opt(it) is Number }
                        if (start != null) item.put("outside_query_range", !range.contains(item.getLong(start)) ||
                            (item.has("ended_at") && item.optLong("ended_at") >= range.before))
                    }
                }
            }
            visit(value)
            return value
        }
    }
}
