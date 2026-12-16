package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal fun processingTools(context: Context, time: ConversationTime, progress: (String) -> Unit): Map<String, ToolDefinition<JSONObject>> {
    val cutoff = time.now.toInstant().toEpochMilli()
    val offsetSchema = JSONObject().put("type", "integer").put("minimum", 0)
    return mapOf(
        "search_sources" to ToolDefinition(time.schema(JsonSchema.obj("query" to JsonSchema.string().put("maxLength", 300),
            "offset" to JSONObject(offsetSchema.toString()).put("maximum", 100_000), required = emptyList())),
            "按关键词查转写原文，每次最多 10 条。has_more 为真时用 next_offset 继续，截断片段用 read_source 核对。") { args ->
            SessionStore.locked(context) { db ->
                progress(appText(R.string.j_find_source, args.optString("query").ifBlank { appText(R.string.j_raw) }))
                val offset = args.optInt("offset", 0)
                val range = time.bounds(args)
                val rows = MemoryStore.search(db, args.optString("query"), range.first, range.second, offset, 11, endedBy = cutoff)
                JSONObject().put("query_range",time.describe(range)).put("sources", JSONArray(rows.take(10).map { it.json(false).put("time",time.local(it.startedAt)) }))
                    .put("has_more", rows.size > 10).put("next_offset", offset + minOf(rows.size, 10))
            }
        },
        "read_source" to ToolDefinition(JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1),
            "offset" to offsetSchema, required = listOf("id")),
            "按转写片段 ID 读取原话和声纹匹配信息，不能传日记 ID。长片段按 next_offset 继续读取。") { args ->
            SessionStore.locked(context) { db ->
                val row = requireNotNull(MemoryStore.read(db, args.getString("id"))) { "原文不存在" }
                require(row.endedAt <= cutoff) { "不能读取当前处理范围之后的原文" }
                progress(appText(R.string.j_read_source, row.text.take(60)))
                val offset = args.optInt("offset", 0)
                require(offset in 0..row.text.length)
                val end = minOf(row.text.length.toLong(), offset.toLong() + 12000).toInt()
                row.json().put("time",time.local(row.startedAt)).put("text", row.text.substring(offset, end)).put("truncated", end < row.text.length)
                    .put("offset", offset).put("next_offset", end).put("has_more", end < row.text.length)
            }
        },
    )
}
