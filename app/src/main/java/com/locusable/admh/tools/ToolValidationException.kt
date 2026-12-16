package com.locusable.admh.tools

import org.json.JSONObject

internal class ToolValidationException(val tool: String, val field: String, message: String) : IllegalArgumentException(message) {
    fun toJson(): JSONObject = JSONObject().put("tool", tool).put("field", field)
        .put("message", message).put("action", "依据字段错误修复后重新提交，不要重复追问原文已提供的信息")
}
