package com.locusable.admh.application.intake


import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.ResponsesCompatibility
import com.locusable.admh.ai.reasoningInclude
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeModelRequest {
    fun request(config: AiConfig, history: JSONArray, createdAt: Long, zone: String,
        source: String? = null, conversation: String? = null): JSONObject =
        IntakeProtocol.command(JSONObject().put("model", config.model.trim()).put("store", false)
            .put("max_output_tokens", 8192).put("instructions", AppPrompts.Agents.intake(com.locusable.admh.AppLanguage.generationInstructions(), IntakeSkills.registry().catalog()))
            .put("include", config.reasoningInclude())
            .put("input", ResponsesCompatibility(config).input(history).apply {
                if (source != null || conversation != null) put(JSONObject().put("role", "user")
                    .put("content", JSONObject().put("source", source ?: JSONObject.NULL)
                        .put("conversation", conversation?.let(::JSONArray) ?: JSONObject.NULL).toString()))
                val initialTime = java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.of(zone))
                put(JSONObject().put("role", "system").put("content", "【时间上下文】\n当前任务初始时间：$initialTime。"))
            }))
}
