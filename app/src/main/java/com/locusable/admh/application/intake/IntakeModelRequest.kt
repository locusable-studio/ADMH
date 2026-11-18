package com.locusable.admh.application.intake

import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.ai.AiConfig
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeModelRequest {
    fun request(config: AiConfig, history: JSONArray, createdAt: Long, zone: String,
        source: String? = null, conversation: String? = null): JSONObject =
        IntakeProtocol.command(config, JSONObject().put("model", config.model.trim()).put("store", false)
            .put("max_output_tokens", 4096).put("instructions", AppPrompts.Agents.intake(com.locusable.admh.AppLanguage.generationInstructions(), IntakeSkills.registry().catalog(), java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.of(zone)).toString()))
            .put("input", AgentTranscript.modelInput(history).apply {
                if (source != null || conversation != null) put(JSONObject().put("role", "user")
                    .put("content", JSONObject().put("source", source ?: JSONObject.NULL)
                        .put("conversation", conversation?.let(::JSONArray) ?: JSONObject.NULL).toString()))
            }))
}
