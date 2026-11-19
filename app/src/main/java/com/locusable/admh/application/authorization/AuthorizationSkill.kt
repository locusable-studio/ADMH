package com.locusable.admh.application.authorization

import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.application.agent.StructuredResultTool

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.domain.authorization.AuthorizationOutcome
import com.locusable.admh.tools.JsonSchema
import org.json.JSONArray
import org.json.JSONObject

internal object AuthorizationSkill {
    suspend fun decide(general: AiConfig, proposal: JSONObject, messages: JSONArray,
        call: suspend (AiConfig, AiProfile, JSONObject) -> String = ResponsesClient::request): AuthorizationOutcome {
        val tool = com.locusable.admh.application.agent.StructuredResultTool(
            id = "review_authorization",
            instructions = AppPrompts.Skills.authorization(),
            outputSchema = JsonSchema.obj(
                "outcome" to JsonSchema.string("approve", "cancel", "revise"),
                "explanation" to JsonSchema.string()),
        ) { interpretation ->
            require(interpretation.getString("explanation").isNotBlank())
            outcome(interpretation.getString("outcome"))
        }
        return com.locusable.admh.application.agent.runTaskAgent(general,
            JSONArray().put(JSONObject().put("role", "user").put("content", state(proposal, messages).toString())),
            tool, request = call)

    }

    private fun state(proposal: JSONObject, messages: JSONArray): JSONObject = JSONObject()
        .put("pendingAuthorization", proposal).put("conversation", JSONArray().apply {
            for (index in 0 until messages.length()) {
                val event = messages.getJSONObject(index)
                val message = JSONObject()
                for (key in listOf("role", "content", "tool", "callId", "responseItems")) {
                    if (event.has(key)) message.put(key, event.get(key))
                }
                put(message)
            }
        })
        .put("latestUser", (messages.length() - 1 downTo 0).firstOrNull {
            val event = messages.getJSONObject(it)
            event.optString("role") == "user" && !event.has("skill_catalog")
        }?.let { messages.getJSONObject(it).getString("content") }.orEmpty())

    private fun outcome(value: String): AuthorizationOutcome = when (value) {
            "approve" -> AuthorizationOutcome.APPROVE
            "cancel" -> AuthorizationOutcome.CANCEL
            "revise" -> AuthorizationOutcome.REVISE
            else -> error("未知授权判断")
    }
}
