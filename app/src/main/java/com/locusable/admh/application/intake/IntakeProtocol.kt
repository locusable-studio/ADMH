package com.locusable.admh.application.intake

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.tools.JsonSchema
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeProtocol {
    fun schemas(): Map<String, JSONObject> {
        val draft = JSONObject(CardExtractionTool.outputSchema.toString())
        draft.put("anyOf", draft.remove("oneOf"))
        val entry = JsonSchema.obj(
            "evidence" to JsonSchema.array(JsonSchema.string()),
            "intent" to IntentTool.outputSchema,
            "operation" to JsonSchema.string("create", "update", "complete"),
            "memoryId" to JsonSchema.string(), "reference" to JsonSchema.string(),
            "draft" to draft, "patch" to CardMutationTool.outputSchema,
            required = listOf("evidence", "intent", "operation"))
        return linkedMapOf(
            "skill" to JsonSchema.obj("name" to JsonSchema.string()),
            "read_session" to JsonSchema.obj("event" to JSONObject().put("type", "integer"), "offset" to JSONObject().put("type", "integer"), "limit" to JSONObject().put("type", "integer"), required = listOf("event")),
            "submit" to JsonSchema.obj("entries" to JsonSchema.array(entry)),
            "search" to JsonSchema.obj("query" to JsonSchema.string(),
                "offset" to JSONObject().put("type", "integer").put("minimum", 0), required = listOf("query")),
            "read" to JsonSchema.obj("id" to JsonSchema.string()),
            "show_cards" to JsonSchema.obj("ids" to JsonSchema.array(JsonSchema.string()),
                "answer" to JsonSchema.string(), required = listOf("ids")),
            "clarify" to ClarificationTool.outputSchema,
            "cancel" to JsonSchema.obj(),
            "acknowledge" to JsonSchema.obj(),
            "complete" to JsonSchema.obj())
    }

    fun command(config: AiConfig, request: JSONObject): JSONObject = request
        .put("tools", JSONArray(schemas().map { (name, schema) ->
            JSONObject().put("type", "function").put("name", name).put("parameters", schema)
                .put("strict", false)
        }))
        .put("parallel_tool_calls", false)
        .put("tool_choice", if (config.supportsThinking && config.thinkingEnabled) "auto" else "required")
        .put("include", JSONArray().put("reasoning.encrypted_content"))

}
