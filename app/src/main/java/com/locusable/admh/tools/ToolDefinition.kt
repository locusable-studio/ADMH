package com.locusable.admh.tools

import org.json.JSONArray
import org.json.JSONObject

internal data class ToolDefinition<T : Any>(
    val schema: JSONObject,
    val description: String,
    val execute: suspend (JSONObject) -> T,
)

internal data class ToolSpec(
    val name: String,
    val schema: JSONObject,
    val description: String,
) {
    fun responsesSchema(): JSONObject = JSONObject().put("type", "function").put("name", name)
        .put("description", description).put("parameters", JSONObject(schema.toString())).put("strict", false)
}

internal class ToolStep(advertised: JSONArray) {
    private val schemas = List(advertised.length(), advertised::getJSONObject).associate { definition ->
        definition.getString("name") to JSONObject(definition.getJSONObject("parameters").toString())
    }

    fun admit(call: ToolCall) {
        val schema = requireNotNull(schemas[call.name]) { "工具未向当前模型开放" }
        require(!call.arguments.has("_argumentError")) { call.arguments.getString("_argumentError") }
        JsonSchema.validate(call.name, schema, call.arguments, "arguments")
    }
}
