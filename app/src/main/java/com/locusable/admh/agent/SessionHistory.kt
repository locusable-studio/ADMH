package com.locusable.admh.agent

import org.json.JSONArray
import org.json.JSONObject

internal object SessionHistory {
    const val TOKEN_BUDGET = ContextTokens.CONTEXT_WINDOW

    fun project(history: JSONArray, state: String = ""): JSONArray {
        if (ContextTokens.input(history) <= TOKEN_BUDGET) return history
        val units = mutableListOf<MutableList<JSONObject>>()
        for (index in 0 until history.length()) {
            val event = history.getJSONObject(index)
            if (units.isEmpty() || event.optString("role") != "tool") units.add(mutableListOf())
            units.last().add(event)
        }
        val kept = mutableListOf<List<JSONObject>>()
        var tokens = 0
        val budget = TOKEN_BUDGET - 3500
        while (units.isNotEmpty()) {
            val original = units.last()
            var unit: List<JSONObject> = original
            var cost = ContextTokens.input(JSONArray(unit))
            if (kept.isEmpty() && cost > budget) {
                unit = original.map { event ->
                    if (event.optString("role") != "tool") event else {
                        val index = (0 until history.length()).first { history.getJSONObject(it) === event }
                        val content = event.getString("content")
                        val preview = ContextTokens.take(content, 1800)
                        JSONObject().put("role", "tool").put("callId", event.getString("callId"))
                            .put("tool", event.getString("tool"))
                            .put("content", JSONObject().put("content", preview).put("truncated", true)
                                .put("event", index).put("next_offset", preview.length).put("has_more", preview.length < content.length)
                                .put("instruction", "这是工具结果的部分原文；用 read_session 按 event 和 next_offset 补读，不要重复调用原工具。").toString())
                    }
                }
                cost = ContextTokens.input(JSONArray(unit))
                if (cost > budget) {
                    unit = unit.filter { it.optString("role") == "tool" }.takeLast(1)
                    cost = ContextTokens.input(JSONArray(unit))
                }
            }
            if (unit.isEmpty() || tokens + cost > budget) break
            units.removeAt(units.lastIndex)
            kept.add(0, unit)
            tokens += cost
        }
        val removed = units.sumOf { it.size }
        val catalog = buildString {
            append("""
                【上下文】
                较早会话已压缩，完整会话仍保存在本地。使用 read_session 按 event、offset 分页读取；不能猜测省略内容。
                完整会话共有 ${history.length()} 个事件，event 范围 0..${history.length() - 1}。当前执行状态：$state
            """.trimIndent()).append('\n')
            for (index in 0 until removed) {
                val event = history.getJSONObject(index)
                if (event.has("skill_catalog")) continue
                append("event=$index role=${event.optString("role")} tool=${event.optString("tool")}: ")
                append(ContextTokens.take(event.optString("content"), 80)).append('\n')
            }
        }
        return JSONArray().put(JSONObject().put("role", "system").put("content", ContextTokens.take(catalog, 3000)))
            .apply { kept.flatten().forEach(::put) }
    }

    fun read(history: JSONArray, event: Int, offset: Int = 0, limit: Int = 4000): JSONObject {
        require(event in 0 until history.length() && limit in 1..12000)
        val value = history.getJSONObject(event)
        val text = value.optString("content").ifBlank { value.optJSONArray("responseItems")?.toString().orEmpty() }
        require(offset in 0..text.length)
        val end = minOf(text.length.toLong(), offset.toLong() + limit).toInt()
        return JSONObject().put("event", event).put("role", value.optString("role"))
            .put("content", text.substring(offset, end)).put("next_offset", end).put("has_more", end < text.length)
    }
}
