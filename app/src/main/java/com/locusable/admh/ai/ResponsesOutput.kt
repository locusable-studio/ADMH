package com.locusable.admh.ai

import com.locusable.admh.agent.ModelCallException
import com.locusable.admh.tools.ToolBatch
import com.locusable.admh.tools.ToolCall
import org.json.JSONArray
import org.json.JSONObject

internal class OutputLimitException : ModelCallException("模型达到输出上限")

internal object ResponsesOutput {
    data class Turn(val items: JSONArray, val calls: List<ToolCall>)

    fun readTurn(body: String): Turn {
        val response = JSONObject(body)
        if (reachedOutputLimit(response)) throw OutputLimitException()
        require(response.optString("status") == "completed") { "模型输出未完成，不能执行截断的工具参数" }
        val items = response.getJSONArray("output")
        val calls = buildList {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                if (item.optString("type") != "function_call") continue
                add(ToolCall.fromResponseItem(item))
            }
        }
        ToolBatch.requireUniqueIds(calls)
        return Turn(items, calls)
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
