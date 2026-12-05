package com.locusable.admh.tools

import org.json.JSONArray
import org.json.JSONObject

internal data class ToolCall(val id: String, val name: String, val arguments: JSONObject) {
    fun toJson() = JSONObject().put("id", id).put("name", name).put("arguments", arguments)
    companion object {
        fun fromJson(value: JSONObject) = ToolCall(value.getString("id"), value.getString("name"), value.getJSONObject("arguments"))

        fun fromResponseItem(item: JSONObject): ToolCall {
            val args = runCatching { JSONObject(item.getString("arguments")) }.getOrElse {
                JSONObject().put("_argumentError", "工具参数必须为合法 JSON 对象，修复后重新调用。")
            }
            return ToolCall(item.getString("call_id"), item.getString("name"), args)
        }

        fun requireSame(accepted: ToolCall, incoming: ToolCall) {
            require(accepted.id == incoming.id && accepted.name == incoming.name &&
                canonicalJson(accepted.arguments) == canonicalJson(incoming.arguments)) { "同一调用标识的参数不能变化" }
        }
    }
}

internal object ToolBatch {
    fun requireUniqueIds(calls: List<ToolCall>) {
        val ids = hashSetOf<String>()
        require(calls.all { it.id.isNotBlank() && ids.add(it.id) }) { "重复或缺少工具调用标识" }
    }

    fun newCalls(calls: List<ToolCall>, accepted: (String) -> ToolCall?): List<ToolCall> {
        requireUniqueIds(calls)
        return calls.filter { call ->
            val prior = accepted(call.id) ?: return@filter true
            ToolCall.requireSame(prior, call)
            false
        }
    }

    fun retainCalls(items: JSONArray, calls: List<ToolCall>): JSONArray {
        val ids = calls.mapTo(hashSetOf(), ToolCall::id)
        return JSONArray(List(items.length(), items::getJSONObject).filter {
            it.optString("type") != "function_call" || it.optString("call_id") in ids
        })
    }

    fun closedResult(status: String, message: String) = JSONObject().put("status", status).put("message", message)
}
