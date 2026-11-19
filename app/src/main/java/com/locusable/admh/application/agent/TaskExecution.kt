package com.locusable.admh.application.agent

import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal data class TaskExecution<T : Any>(
    val history: JSONArray? = null,
    val checkpoint: suspend (JSONArray) -> Unit = {},
    val commit: (suspend (T, JSONObject) -> Unit)? = null,
    val tools: Map<String, ToolDefinition<JSONObject>> = emptyMap(),
    val maxSteps: Int? = null,
    val maxOutputTokens: Int = 8192,
    val longTermMemory: String = "",
)
