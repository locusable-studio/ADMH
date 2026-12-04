package com.locusable.admh.ai

import com.locusable.admh.tools.ToolCall
import org.json.JSONArray
import org.json.JSONObject

internal object ResponsesOutput {
    data class Turn(val items: JSONArray, val calls: List<ToolCall>)

    fun readTurn(body: String): Turn {
        val response = JSONObject(body)
        require(response.optString("status") == "completed") { "模型输出未完成，不能执行截断的工具参数" }
        val items = response.getJSONArray("output")
        val calls = buildList {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                if (item.optString("type") != "function_call") continue
                val arguments = runCatching { JSONObject(item.getString("arguments")) }.getOrElse {
                    JSONObject().put("_argumentError", "工具参数必须为合法 JSON 对象，修复后重新调用。")
                }
                add(ToolCall(item.getString("call_id"), item.getString("name"), arguments))
            }
        }
        require(calls.all { it.id.isNotBlank() } && calls.map(ToolCall::id).toSet().size == calls.size) {
            "重复或缺少工具调用标识"
        }
        return Turn(items, calls)
    }

    fun readCommand(body: String): String {
        val (output, calls) = readTurn(body)
        if (calls.size != 1) return JSONObject().put("tool", if (calls.isEmpty()) "_response" else "_parallel")
            .put("_responseItems", output).toString()
        val call = calls.single()
        return call.arguments.put("tool", call.name).put("_callId", call.id).put("_responseItems", output).toString()
    }

    fun reasoningSummary(items: JSONArray): String = buildList {
        for (index in 0 until items.length()) {
            val item = items.getJSONObject(index)
            if (item.optString("type") != "reasoning") continue
            val summary = reasoningParts(item.optJSONArray("summary"), "summary_text")
            addAll(summary.ifEmpty { reasoningParts(item.optJSONArray("content"), "reasoning_text") })
        }
    }.joinToString("\n\n")

    private fun reasoningParts(parts: JSONArray?, type: String): List<String> = buildList {
        if (parts == null) return@buildList
        for (index in 0 until parts.length()) {
            val part = parts.optJSONObject(index) ?: continue
            if (part.optString("type") == type) part.optString("text").trim().takeIf(String::isNotEmpty)?.let(::add)
        }
    }

    fun reachedOutputLimit(response: JSONObject): Boolean = response.optString("status") == "incomplete" &&
        response.optJSONObject("incomplete_details")?.optString("reason") == "max_output_tokens"

    fun outputText(body: String): String {
        val response = JSONObject(body)
        require(response.optString("status") == "completed") { "模型输出未完成" }
        return messageText(response.getJSONArray("output")).also { require(it.isNotBlank()) { "接口未返回文本输出" } }
    }

    fun messageText(output: JSONArray): String = buildString {
        for (i in 0 until output.length()) {
            val message = output.getJSONObject(i)
            if (message.optString("type") != "message") continue
            val parts = message.optJSONArray("content") ?: continue
            for (j in 0 until parts.length()) {
                val part = parts.getJSONObject(j)
                check(part.optString("type") != "refusal") { "模型拒绝了请求" }
                if (part.optString("type") == "output_text") append(part.getString("text"))
            }
        }
    }

}
