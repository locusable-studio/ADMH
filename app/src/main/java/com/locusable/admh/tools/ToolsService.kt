package com.locusable.admh.tools

import com.locusable.admh.tools.ToolCall
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal data class ToolDefinition<T : Any>(
    val schema: JSONObject,
    val description: String = "",
    val execute: suspend (JSONObject) -> T,
)

internal class ToolsService<T : Any> {
    private val definitions = linkedMapOf<String, ToolDefinition<T>>()

    fun register(name: String, definition: ToolDefinition<T>) {
        require(name.matches(Regex("[a-z][a-z0-9_]*"))) { "Invalid tool name: $name" }
        check(name !in definitions) { "Tool already registered: $name" }
        definitions[name] = definition.copy(schema = JSONObject(definition.schema.toString()))
    }

    fun schemas(): JSONArray = JSONArray(definitions.map { (name, tool) ->
        JSONObject().put("type", "function").put("name", name).put("description", tool.description)
            .put("parameters", JSONObject(tool.schema.toString())).put("strict", false)
    })

    suspend fun execute(call: ToolCall): T {
        currentCoroutineContext().ensureActive()
        require(!call.arguments.has("_argumentError")) { call.arguments.getString("_argumentError") }
        val tool = requireNotNull(definitions[call.name]) { "Unknown or unavailable tool: ${call.name}" }
        JsonSchema.validate(call.name, tool.schema, call.arguments, "arguments")
        return tool.execute(call.arguments)
    }
}
