package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.resolveJournalTime
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal fun evidenceTools(
    context: Context, sources: Set<String>, blocks: Map<String, JournalBlock>? = null,
    cutoff: Long = Long.MAX_VALUE,
): Map<String, ToolDefinition<JSONObject>> {
    val zone = ZoneId.systemDefault()
    fun id() = JsonSchema.string().put("minLength", 1)
    suspend fun source(key: String): MemorySegment {
        require(key in sources) { "只能核对当前任务的原文" }
        return requireNotNull(SessionStore.read(context) { MemoryStore.read(it, key) })
    }
    return buildMap {
        if (sources.isNotEmpty()) {
            put("read_source", ToolDefinition(JsonSchema.obj("id" to id()), "按当前材料的原文 ID 核实发言、时间和声纹。") {
                source(it.getString("id")).json()
            })
            put("resolve_datetime", ToolDefinition(JsonSchema.obj("source_id" to id(),
                "days" to JSONObject().put("type","integer").put("minimum",-36500).put("maximum",36500),
                "minutes" to JSONObject().put("type","integer").put("minimum",-1000000).put("maximum",1000000),
                "clock" to JsonSchema.string(), required = listOf("source_id")),
                "以指定原文发言时间推算日期，days 和明确钟点 clock 可组合，minutes 单独使用。") { args ->
                val base = Instant.ofEpochMilli(source(args.getString("source_id")).startedAt).atZone(zone)
                fun number(key: String) = if (args.has(key)) args.getInt(key) else null
                JSONObject().put("resolved", resolveJournalTime(base,"",number("days"),args.optString("clock"),number("minutes")))
            })
            if (cutoff != Long.MAX_VALUE) put("read_source_context", ToolDefinition(JsonSchema.obj("id" to id()),
                "查看同次录音邻近发言，帮助理解指代。不要把上下文片段填入本批 sources。") { args ->
                val center = source(args.getString("id"))
                val rows = SessionStore.read(context) { MemoryStore.neighbors(it,center,cutoff) }
                JSONObject().put("context", JSONArray(rows.map { it.json(false) }))
            })
        }
        if (blocks != null) put("read_journal", ToolDefinition(JsonSchema.obj("id" to id()),
            "按当前任务提供的日记 ID 回看完整内容、关联页面和来源。") { args ->
            val block = requireNotNull(blocks[args.getString("id")]) { "只能查询当前材料中的记录" }
            JSONObject().put("title",block.title).put("body",block.body).put("pages",JSONArray(block.pages))
                .put("source_ids",JSONArray(SessionStore.read(context) { JournalStore.sourceIds(it, block.id) }.filter { it in sources }))
        })
    }
}
