package com.locusable.admh.tools

import org.json.JSONObject

internal data class ToolCall(val id: String, val name: String, val arguments: JSONObject) {
    companion object {

        fun fromResponseItem(item: JSONObject): ToolCall {
            val args = runCatching { JSONObject(item.getString("arguments")) }.getOrElse {
                JSONObject().put("_argumentError", "工具参数必须为合法 JSON 对象，修复后重新调用。")
            }
            return ToolCall(item.getString("call_id"), item.getString("name"), args)
        }


    }
}

internal object ToolBatch {
    fun requireUniqueIds(calls: List<ToolCall>) {
        val ids = hashSetOf<String>()
        require(calls.all { it.id.isNotBlank() && ids.add(it.id) }) { "重复或缺少工具调用标识" }
    }
}
