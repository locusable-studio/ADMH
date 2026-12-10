package com.locusable.admh.agent


import com.locusable.admh.tools.ToolCall
import org.json.JSONArray
import org.json.JSONObject

internal object AgentTranscript {
    fun toolResult(callId: String, tool: String, result: JSONObject): JSONObject {
        val visible = JSONObject(result.toString())
        val prepared = visible.remove("_prepared")
        return JSONObject().put("role", "tool").put("callId", callId).put("tool", tool)
            .put("content", visible.toString()).apply {
                if (prepared != null) put("prepared", prepared)
            }
    }

    private fun command(event: JSONObject): JSONObject? =
        if (event.optString("role") == "assistant" && event.has("callId"))
            runCatching { JSONObject(event.getString("content")) }.getOrNull()?.takeIf { it.has("tool") }
        else null

    fun toolCalls(event: JSONObject): List<ToolCall> {
        val command = command(event)
        val items = event.optJSONArray("responseItems") ?: command?.optJSONArray("_responseItems")
        if (items != null) return List(items.length(), items::getJSONObject)
            .filter { it.optString("type") == "function_call" }.map(ToolCall::fromResponseItem)
        if (command == null) return emptyList()
        val name = command.getString("tool")
        listOf("tool", "_callId", "_responseItems", "_responseRoute").forEach(command::remove)
        return listOf(ToolCall(event.getString("callId"), name, command))
    }

    fun toolCallIds(event: JSONObject): List<String> {
        val command = command(event)
        val items = event.optJSONArray("responseItems") ?: command?.optJSONArray("_responseItems")
        if (items == null) return if (command == null) emptyList() else listOf(event.getString("callId"))
        return (0 until items.length()).map(items::getJSONObject)
            .filter { it.optString("type") == "function_call" }.map { it.getString("call_id") }
    }

    fun modelInput(events: JSONArray, omitTool: (JSONObject, String) -> Boolean = { _, _ -> false },
        projectItem: (JSONObject, JSONObject, Boolean) -> JSONObject? = { _, item, _ -> item },
    ): JSONArray = JSONArray().apply {
        val calls = mutableSetOf<String>()
        fun appendCall(item: JSONObject, index: Int) {
            put(item)
            val id = item.getString("call_id")
            calls.add(id)
            val hasResult = (index + 1 until events.length()).any {
                val next = events.getJSONObject(it)
                next.optString("role") == "tool" && next.optString("callId") == id
            }
            if (!hasResult) put(JSONObject().put("type", "function_call_output").put("call_id", id)
                .put("output", JSONObject().put("status", "interrupted")
                    .put("instruction", "此调用没有已记录结果；读取卡片现状后继续，不假设执行成功。").toString()))
        }
        for (index in 0 until events.length()) {
            val event = events.getJSONObject(index)
            // The current Skill catalog is supplied in the request instructions.
            if (event.has("skill_catalog") || event.has("model_request_attempt") || event.has("turn_end")) continue
            if (event.has("toolSteps") && event.optString("content").isBlank()) continue
            val command = command(event)
            val responseItems = event.optJSONArray("responseItems") ?: command?.optJSONArray("_responseItems")
            if (responseItems != null) {
                val retained = List(responseItems.length(), responseItems::getJSONObject).filterNot {
                    it.optString("type") == "function_call" && omitTool(event, it.getString("name"))
                }
                val partialResponse = retained.size != responseItems.length()
                for (raw in retained) {
                    val item = projectItem(event, raw, partialResponse) ?: continue
                    if (item.optString("type") == "function_call") appendCall(item, index) else put(item)
                }
            } else if (command != null) {
                val id = event.getString("callId")
                val name = command.getString("tool")
                if (omitTool(event, name)) continue
                command.remove("tool")
                command.remove("_callId")
                command.remove("_responseRoute")
                command.remove("_argumentError")
                appendCall(JSONObject().put("type", "function_call").put("call_id", id)
                    .put("name", name).put("arguments", command.toString()), index)
            } else if (event.optString("role") == "tool") {
                val name = event.getString("tool")
                if (omitTool(event, name)) continue
                val id = event.getString("callId")
                if (id !in calls) {
                    put(JSONObject().put("type", "function_call").put("call_id", id)
                        .put("name", name).put("arguments", "{}"))
                }
                put(JSONObject().put("type", "function_call_output").put("call_id", id)
                    .put("output", event.getString("content")))
            } else {
                val role = event.getString("role")
                if (role == "assistant" && event.optString("content").isBlank()) continue
                val answer = event.optJSONObject("clarificationAnswer")?.takeIf { role == "user" }
                val content = if (answer == null) event.getString("content")
                    else JSONObject().put("clarificationAnswer", answer).toString()
                put(JSONObject().put("role", role).put("content", content))
            }
        }
    }
}

internal data class AgentToolResult(val output: JSONObject, val concluded: Boolean = false, val committed: Boolean = false)
