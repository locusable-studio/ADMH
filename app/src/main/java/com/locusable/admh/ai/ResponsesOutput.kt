package com.locusable.admh.ai


import org.json.JSONArray
import org.json.JSONObject

internal object ResponsesOutput {
    fun readCommand(body: String): String {
        val response = JSONObject(body)
        require(response.optString("status") == "completed") { "模型输出未完成，不能执行截断的工具参数" }
        val output = response.getJSONArray("output")
        val calls = (0 until output.length()).map { output.getJSONObject(it) }.filter { it.optString("type") == "function_call" }
        if (calls.size != 1) return JSONObject().put("tool", if (calls.isEmpty()) "_response" else "_parallel")
            .put("_responseItems", output).toString()
        val call = calls.single()
        val name = call.getString("name")
        val arguments = runCatching { JSONObject(call.getString("arguments")) }.getOrElse {
            JSONObject().put("_argumentError", "工具参数必须为合法 JSON 对象，修复后重新调用。")
        }
        val callId = call.getString("call_id")
        require(callId.isNotBlank())
        return arguments.put("tool", name).put("_callId", callId).put("_responseItems", output).toString()
    }

    fun outputText(body: String): String {
        val response = JSONObject(body)
        require(response.optString("status") == "completed") { "模型输出未完成" }
        val output = response.getJSONArray("output")
        return buildString {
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
        }.also { require(it.isNotBlank()) { "接口未返回文本输出" } }
    }

}
