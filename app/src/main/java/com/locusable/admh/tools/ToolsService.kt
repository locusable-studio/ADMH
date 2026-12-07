package com.locusable.admh.tools

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

internal data class ToolDefinition<T : Any>(
    val schema: JSONObject,
    val description: String = "",
    val execute: suspend (JSONObject) -> T,
)

internal data class ToolSpec(
    val name: String,
    val schema: JSONObject,
    val description: String,
    val modelVisible: Boolean = true,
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

internal class ToolsService<T : Any> {
    private val definitions = linkedMapOf<String, Pair<ToolSpec, suspend (ToolCall) -> T>>()

    fun register(name: String, definition: ToolDefinition<T>) {
        register(ToolSpec(name, definition.schema, definition.description)) { definition.execute(it.arguments) }
    }

    fun registerAll(specs: Iterable<ToolSpec>, execute: suspend (ToolCall) -> T) {
        specs.forEach { register(it, execute) }
    }

    fun register(spec: ToolSpec, execute: suspend (ToolCall) -> T) {
        require(spec.name.matches(Regex("[a-z][a-z0-9_]*"))) { "Invalid tool name: ${spec.name}" }
        check(spec.name !in definitions) { "Tool already registered: ${spec.name}" }
        definitions[spec.name] = spec.copy(schema = JSONObject(spec.schema.toString())) to execute
    }

    fun schemas(allowed: (String) -> Boolean = { true }): JSONArray = JSONArray(definitions.values.map { it.first }
        .filter { it.modelVisible && allowed(it.name) }.map(ToolSpec::responsesSchema))

    suspend fun execute(call: ToolCall, step: ToolStep): T {
        currentCoroutineContext().ensureActive()
        step.admit(call)
        val (spec, dispatch) = checkNotNull(definitions[call.name]) { "Tool not registered: ${call.name}" }
        require(spec.modelVisible) { "工具未向当前模型开放" }
        JsonSchema.validate(call.name, spec.schema, call.arguments, "arguments")
        return dispatch(call)
    }
}
