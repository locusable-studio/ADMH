package com.locusable.admh.application.intake

import org.json.JSONArray
import org.json.JSONObject

internal object SourceEvidence {
    fun text(entry: JSONObject, source: String): String {
        val parts = entry.optJSONArray("evidence")
        if (parts == null) return entry.getString("text").also {
            require(it.isNotBlank() && source.contains(it)) { "text必须引用用户原文；跨轮次事实使用evidence片段" }
        }
        require(parts.length() in 1..50) { "evidence需要1到50个原文片段" }
        return (0 until parts.length()).map { index ->
            val part = parts.getString(index)
            require(part.isNotBlank() && source.contains(part)) { "evidence[$index]不是用户原文片段" }
            part
        }.joinToString("\n")
    }

    fun attach(draft: JSONObject, entry: JSONObject, source: String) {
        val parts = entry.optJSONArray("evidence") ?: JSONArray().put(entry.getString("text"))
        val spans = JSONArray()
        for (index in 0 until parts.length()) {
            val quote = parts.getString(index)
            val start = source.indexOf(quote)
            require(start >= 0)
            spans.put(JSONObject().put("quote", quote).put("start", start).put("end", start + quote.length))
        }
        draft.put("sourceEvidence", spans)
    }

    fun validate(draft: JSONObject, source: String) {
        val spans = draft.optJSONArray("sourceEvidence")
        if (spans == null) {
            val text = draft.getString("text")
            require(text.isNotBlank() && source.contains(text)) { "草稿缺少原文依据" }
            return
        }
        require(spans.length() in 1..50)
        val text = (0 until spans.length()).joinToString("\n") { index ->
            val span = spans.getJSONObject(index)
            val start = span.getInt("start")
            val end = span.getInt("end")
            require(start >= 0 && end > start && end <= source.length)
            span.getString("quote").also { require(source.substring(start, end) == it) }
        }
        require(draft.getString("text") == text) { "草稿原文与证据不一致" }
    }
}
