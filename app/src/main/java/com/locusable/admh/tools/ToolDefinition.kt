package com.locusable.admh.tools

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Only load may overlap other reads. Admission and commit belong to the step driver. */
internal class ToolWork<T : Any>(
    val load: suspend () -> T,
    val commit: suspend (T) -> Unit = {},
) {
    suspend fun execute() = load().also {
        currentCoroutineContext().ensureActive()
        commit(it)
    }
}

internal class ToolDefinition<T : Any> private constructor(
    val schema: JSONObject,
    val description: String,
    val concurrent: Boolean,
    val prepare: (JSONObject) -> ToolWork<T>,
) {
    constructor(schema: JSONObject, description: String, execute: suspend (JSONObject) -> T) :
        this(schema,description,false,{ args -> ToolWork({ execute(args) }) })

    suspend fun execute(args: JSONObject) = prepare(args).execute()

    fun before(transform: (JSONObject) -> JSONObject) =
        ToolDefinition(schema,description,concurrent) { args -> prepare(transform(args)) }

    fun after(accept: suspend (JSONObject,T) -> Unit) =
        ToolDefinition(schema,description,concurrent) { args ->
            val work = prepare(args)
            ToolWork(work.load) { value ->
                work.commit(value)
                accept(args,value)
            }
        }

    companion object {
        fun <T : Any> read(schema: JSONObject, description: String, prepare: (JSONObject) -> ToolWork<T>) =
            ToolDefinition(schema,description,true,prepare)
    }
}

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
