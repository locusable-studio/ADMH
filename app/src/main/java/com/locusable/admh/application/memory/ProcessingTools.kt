package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal fun processingTools(context: Context, cutoff: Long): Map<String, ToolDefinition<JSONObject>> {
    val offsetSchema = JSONObject().put("type", "integer").put("minimum", 0)
    return mapOf(
        "search_sources" to ToolDefinition(JsonSchema.obj("query" to JsonSchema.string().put("maxLength", 300),
            "offset" to JSONObject(offsetSchema.toString()).put("maximum", 100_000), required = listOf("query"))) { args ->
            SessionStore.locked(context) { db ->
                val offset = args.optInt("offset", 0)
                val rows = MemoryStore.search(db, args.getString("query"), 0, cutoff, offset, 11, endedBy = cutoff)
                JSONObject().put("sources", JSONArray(rows.take(10).map { it.json(false) }))
                    .put("has_more", rows.size > 10).put("next_offset", offset + minOf(rows.size, 10))
            }
        },
        "read_source" to ToolDefinition(JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1),
            "offset" to offsetSchema, required = listOf("id"))) { args ->
            SessionStore.locked(context) { db ->
                val row = requireNotNull(MemoryStore.read(db, args.getString("id"))) { "原文不存在" }
                require(row.endedAt <= cutoff) { "不能读取当前处理范围之后的原文" }
                val offset = args.optInt("offset", 0)
                require(offset in 0..row.text.length)
                val end = minOf(row.text.length.toLong(), offset.toLong() + 12000).toInt()
                row.json().put("text", row.text.substring(offset, end)).put("truncated", end < row.text.length)
                    .put("offset", offset).put("next_offset", end).put("has_more", end < row.text.length)
            }
        },
    )
}
