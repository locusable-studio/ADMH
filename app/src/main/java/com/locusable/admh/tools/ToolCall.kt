package com.locusable.admh.tools

import org.json.JSONObject

internal data class ToolCall(val id: String, val name: String, val arguments: JSONObject) {
    fun toJson() = JSONObject().put("id", id).put("name", name).put("arguments", arguments)
    companion object {
        fun fromJson(value: JSONObject) = ToolCall(value.getString("id"), value.getString("name"), value.getJSONObject("arguments"))
    }
}
