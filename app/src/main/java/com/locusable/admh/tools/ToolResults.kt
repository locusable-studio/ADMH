package com.locusable.admh.tools


import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal fun canonicalJson(value: Any?): String = when (value) {
    is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonicalJson(value.get(it)) }
    is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
    is String -> JSONObject.quote(value)
    else -> value?.toString() ?: "null"
}

internal fun toolFailure(error: Exception): JSONObject {
    if (error is CancellationException) throw error
    return JSONObject().put("status", "error").put("message", error.message ?: "工具执行失败")
        .put("instruction", "读取当前状态并修复参数；不要重复已成功的操作，也不要把工具错误当作缺少用户事实。")
}
