package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.tools.ToolWork
import org.json.JSONArray
import org.json.JSONObject

internal fun processingTools(context: Context, time: ConversationTime, progress: (String) -> Unit): Map<String, ToolDefinition<JSONObject>> {
    val cutoff = time.now.toInstant().toEpochMilli()
    val offsetSchema = JSONObject().put("type", "integer").put("minimum", 0)
    return mapOf(
        "semantic_sources" to ToolDefinition.read(JsonSchema.obj("query" to JsonSchema.string().put("maxLength",300).put("minLength",1),
            "self_only" to JSONObject().put("type","boolean").put("description","仅限本人声纹明确匹配的发言"),
            required=listOf("query")),
            "用自然语言找语义相关的转写片段，最多返回 8 条候选。用原文和声纹核对发言者。") { args ->
            val q = args.getString("query").trim()
            require(q.isNotEmpty()) { "语义查询需要关键词" }
            progress(searchStep(R.string.j_find_semantic, q))
            val range = time.bounds()
            ToolWork(load = {
                val matches = MemoryVectors.search(context,q,range.first,range.second,limit=8,endedBy=cutoff,
                    speaker=if (args.optBoolean("self_only")) "self" else "")
                JSONObject().put("query_range", time.describe(range)).put("candidates_only",true)
                    .put("matches",JSONArray(matches.map { it.json(false).put("time",time.local(it.startedAt)) }))
            })
        },
        "search_sources" to ToolDefinition.read(SearchWindow.schema(JsonSchema.obj("query" to JsonSchema.string().put("maxLength", 300),
            "self_only" to JSONObject().put("type", "boolean").put("description", "仅返回本人声纹明确匹配的发言，不包含仅被提及的片段"),
            "offset" to JSONObject(offsetSchema.toString()).put("maximum", 100_000), required = emptyList())),
            "按一个连续短语或实体别名查转写原文，每次最多 10 条。has_more 为真时用 next_offset 继续，截断片段用 read_source 核对。") { args ->
            val query = args.optString("query").trim()
            progress(searchStep(R.string.j_find_source,query))
            ToolWork(load = {
                SessionStore.readSnapshot(context) { db ->
                    val window = SearchWindow.from(args)
                    val range = time.bounds()
                    val rows = MemoryStore.search(db, query, range.first, range.second, window.offset, window.size + 1, ascending = window.ascending,
                        speaker = if (args.optBoolean("self_only")) "self" else "", endedBy = cutoff)
                    val batch = rows.take(window.size)
                    val names = if (query.isNotEmpty() && batch.any { it.text.length > 500 })
                        JournalStore.searchNames(db,query) else emptyList()
                    JSONObject().put("query_range",time.describe(range)).put("sources", JSONArray(batch.map { row ->
                        row.json(false).put("time",time.local(row.startedAt)).apply {
                            if (getBoolean("truncated")) {
                                val start = names.map { row.text.indexOf(it,ignoreCase=true) }.filter { it >= 0 }.minOrNull()
                                if (start != null) {
                                    val offset = (start - 100).coerceAtLeast(0)
                                    put("text",row.text.drop(offset).take(500)).put("offset",offset)
                                }
                            }
                        }
                    }))
                        .put("has_more", rows.size > window.size).put("next_offset", window.offset + minOf(rows.size, window.size))
                }
            })
        },
        "read_source_context" to ToolDefinition.read(JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1)),
            "按原文 ID 读取同次录音前后两分钟内各最多 3 条相邻发言，结合上下文理解指代，逐条判断发言者。") { args ->
            progress(appText(R.string.j_source_context))
            val range = time.bounds()
            ToolWork(load = {
                SessionStore.readSnapshot(context) { db ->
                    val center = requireNotNull(MemoryStore.readForAi(db, args.getString("id"))) { "原文不存在" }
                    require(center.endedAt <= cutoff) { "不能读取本轮提问后的原文" }
                    val rows = MemoryStore.neighbors(db, center, cutoff)
                    JSONObject().put("source_id", center.id).put("sources", JSONArray(rows.map {
                        it.json(false).put("time", time.local(it.startedAt))
                            .put("outside_query_range", it.startedAt !in range.first until range.second)
                    }))
                }
            })
        },
        "read_source" to ToolDefinition.read(JsonSchema.obj("id" to JsonSchema.string().put("minLength", 1),
            "offset" to offsetSchema, required = listOf("id")),
            "按转写片段 ID 读取原话和声纹匹配信息，不能传日记 ID。长片段按 next_offset 继续读取。") { args ->
            progress(appText(R.string.j_read_source))
            ToolWork(load = {
                SessionStore.readSnapshot(context) { db ->
                    val row = requireNotNull(MemoryStore.readForAi(db, args.getString("id"))) { "原文不存在" }
                    require(row.endedAt <= cutoff) { "不能读取当前处理范围之后的原文" }
                    val offset = args.optInt("offset", 0)
                    require(offset in 0..row.text.length)
                    val end = minOf(row.text.length.toLong(), offset.toLong() + 12000).toInt()
                    val range = time.bounds()
                    row.json().put("time",time.local(row.startedAt)).put("text", row.text.substring(offset, end)).put("truncated", end < row.text.length)
                        .put("outside_query_range",row.startedAt !in range.first until range.second)
                        .put("offset", offset).put("next_offset", end).put("has_more", end < row.text.length)
                }
            })
        },
    )
}
