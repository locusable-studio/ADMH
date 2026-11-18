package com.locusable.admh.capture

import org.json.JSONArray
import org.json.JSONObject

internal fun toolResponse(name: String, arguments: JSONObject): String = JSONObject()
    .put("status", "completed").put("output", JSONArray().put(JSONObject()
        .put("type", "function_call").put("call_id", java.util.UUID.randomUUID().toString())
        .put("name", name).put("arguments", arguments.toString()))).toString()

internal fun validated(body: JSONObject): Boolean {
    val input = body.getJSONArray("input")
    val last = input.getJSONObject(input.length() - 1)
    return last.optString("type") == "function_call_output" &&
        JSONObject(last.getString("output")).optString("status") == "validated"
}
