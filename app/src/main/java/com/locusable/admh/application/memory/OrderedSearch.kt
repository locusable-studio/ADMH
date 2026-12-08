package com.locusable.admh.application.memory

import com.locusable.admh.domain.query.QueryWindow
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Deterministic ordinal/list selection for topics and recollections. */
internal object OrderedSearch {
    fun requested(args: JSONObject) = listOf("position", "order", "page_size", "query_anchor").any(args::has)

    fun select(args: JSONObject, range: QueryWindow, kind: String, rows: List<JSONObject>, timeKey: String): JSONObject {
        val position = args.optLong("position", 1)
        val size = args.optLong("page_size", 1)
        val order = args.optString("order", "asc")
        if (position !in 1..MemoryContextTools.MAX_QUERY_INDEX.toLong() || size !in 1..10 || order !in setOf("asc", "desc")) {
            return JSONObject().put("status", "unsupported").put("reason", "unsupported_query_parameters").put("query_range", range.json())
        }
        val sorted = rows.sortedWith(compareBy<JSONObject> { it.getLong(timeKey) }.thenBy { it.getString("id") })
            .let { if (order == "desc") it.asReversed() else it }
        val digest = MessageDigest.getInstance("SHA-256")
        val fingerprint = JSONArray().put(range.json()).put(order).put(args.optString("query")).put(JSONArray(sorted))
        val anchor = digest.digest(fingerprint.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val result = JSONObject().put("status", "ok").put("query_range", range.json()).put("count", sorted.size)
            .put("position", position).put("order", order).put("query_anchor", anchor)
        if (args.optString("query_anchor").let { it.isNotBlank() && it != anchor })
            return result.put("status", "changed").put("reason", "ordered_query_changed")
        val index = position.toInt() - 1
        if (size == 1L) return result.put(kind, sorted.getOrNull(index) ?: JSONObject.NULL)
        val selected = sorted.drop(index).take(minOf(size.toInt(), MemoryContextTools.MAX_QUERY_INDEX - index))
        val next = position + selected.size
        return result.put(if (kind == "topic") "topics" else "notes", JSONArray(selected))
            .put("next_position", if (next <= sorted.size && next <= MemoryContextTools.MAX_QUERY_INDEX && selected.isNotEmpty()) next else JSONObject.NULL)
            .put("pagination_limited", next <= sorted.size && next > MemoryContextTools.MAX_QUERY_INDEX && selected.isNotEmpty())
    }
}
