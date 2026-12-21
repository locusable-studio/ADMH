package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal fun processingTools(context: Context, time: ConversationTime, progress: (String) -> Unit): Map<String, ToolDefinition<JSONObject>> {
    val cutoff = time.now.toInstant().toEpochMilli()
    val offsetSchema = JSONObject().put("type", "integer").put("minimum", 0)
    return mapOf(
        "semantic_sources" to ToolDefinition(JsonSchema.obj("query" to JsonSchema.string().put("maxLength",300).put("minLength",1)),
            "用自然语言找语义相关的转写片段，最多返回 8 条候选。用原文和声纹核对发言者。") { args ->
            val q = args.getString("query")
            progress(appText(R.string.j_find_semantic, q))
            val range = time.bounds()
            val matches = MemoryVectors.search(context,q,range.first,range.second,limit=8,endedBy=cutoff)
            JSONObject().put("query_range", time.describe(range)).put("matches",JSONArray(matches.map { it.json(false).put("time",time.local(it.startedAt)) }))
        },
        "search_sources" to ToolDefinition(SearchWindow.schema(JsonSchema.obj("query" to JsonSchema.string().put("maxLength", 300),
            "self_only" to JSONObject().put("type", "boolean").put("description", "仅返回本人声纹明确匹配的发言，不包含仅被提及的片段"),
            "offset" to JSONObject(offsetSchema.toString()).put("maximum", 100_000), required = emptyList())),
            "按关键词查转写原文，每次最多 10 条。has_more 为真时用 next_offset 继续，截断片段用 read_source 核对。") { args ->
            SessionStore.locked(context) { db ->
                progress(appText(R.string.j_find_source, args.optString("query").ifBlank { appText(R.string.j_raw) }))
                val window = SearchWindow.from(args)
                val range = time.bounds()
                val rows = MemoryStore.search(db, args.optString("query"), range.first, range.second, window.offset, window.size + 1, ascending = window.ascending,
                    speaker = if (args.optBoolean("self_only")) "self" else "", endedBy = cutoff)
                JSONObject().put("query_range",time.describe(range)).put("sources", JSONArray(rows.take(window.size).map { it.json(false).put("time",time.local(it.startedAt)) }))
                    .put("has_more", rows.size > window.size).put("next_offset", window.offset + minOf(rows.size, window.size))
            }
        },
        "read_source_context" to ToolDefinition(JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1)),
            "按原文 ID 读取同次录音前后两分钟内各最多 3 条相邻发言，结合上下文理解指代，逐条判断发言者。") { args ->
            progress(appText(R.string.j_source_context))
            val range = time.bounds()
            SessionStore.readSnapshot(context) { db ->
                val center = requireNotNull(MemoryStore.readForAi(db, args.getString("id"))) { "原文不存在" }
                require(center.endedAt <= cutoff) { "不能读取本轮提问后的原文" }
                val rows = MemoryStore.neighbors(db, center, cutoff)
                JSONObject().put("source_id", center.id).put("sources", JSONArray(rows.map {
                    it.json(false).put("time", time.local(it.startedAt))
                        .put("outside_query_range", it.startedAt !in range.first until range.second)
                }))
            }
        },
        "read_source" to ToolDefinition(JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1),
            "offset" to offsetSchema, required = listOf("id")),
            "按转写片段 ID 读取原话和声纹匹配信息，不能传日记 ID。长片段按 next_offset 继续读取。") { args ->
            SessionStore.locked(context) { db ->
                val row = requireNotNull(MemoryStore.readForAi(db, args.getString("id"))) { "原文不存在" }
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
