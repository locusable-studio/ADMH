package com.locusable.admh

import org.json.JSONArray
import org.json.JSONObject

internal fun chatTextResponse(text: String): String = JSONObject().put("status", "completed")
    .put("output", JSONArray().put(JSONObject().put("type", "message").put("role", "assistant")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", text))))).toString()
