package com.locusable.admh.agent

import org.json.JSONArray
import org.json.JSONObject

internal object SessionHistory {
    const val TOKEN_BUDGET = 16000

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
        while (units.isNotEmpty()) {
            val unit = units.last()
            val cost = ContextTokens.input(JSONArray(unit))
            if (tokens + cost > TOKEN_BUDGET / 2) break
            units.removeAt(units.lastIndex)
            kept.add(0, unit)
            tokens += cost
        }
        val removed = units.sumOf { it.size }
        val catalog = buildString {
            append("较早会话已压缩，完整会话仍保存在本地。使用 read_session 按 event、offset 分页读取；不能猜测省略内容。\n")
            append("完整会话共有 ${history.length()} 个事件，event 范围 0..${history.length() - 1}。当前执行状态：$state\n")
            for (index in 0 until removed) {
                val event = history.getJSONObject(index)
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
