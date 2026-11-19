package com.locusable.admh.application.conversation

import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.agent.AgentTranscript
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.ResponsesOutput
import com.locusable.admh.application.intake.CardExtractionTool
import com.locusable.admh.domain.query.QueryWindow
import com.locusable.admh.tools.JsonSchema
import org.json.JSONArray
import org.json.JSONObject

internal object ChatAgentProtocol {
    private fun integer() = JSONObject().put("type", "integer")
    private fun boolean() = JSONObject().put("type", "boolean")
    private fun strings() = JsonSchema.array(JsonSchema.string())

    fun schemas(includeInternal: Boolean = false): Map<String, JSONObject> {
        val structured = JSONObject(CardExtractionTool.outputSchema.toString())
        structured.put("anyOf", structured.remove("oneOf"))
        val change = JsonSchema.obj(
            "operation" to JsonSchema.string("create", "edit", "complete", "cancel_reminder"),
            "id" to JsonSchema.string(), "revision" to integer(),
            "content" to JsonSchema.string(), "title" to JsonSchema.string(), "tags" to strings(),
            "edits" to JsonSchema.array(JsonSchema.obj("before" to JsonSchema.string(), "after" to JsonSchema.string())),
            "sources" to strings(), "memory_sources" to strings(), "structured" to structured,
            required = listOf("operation"))
        return linkedMapOf(
            "skill" to JsonSchema.obj("name" to JsonSchema.string()),
            "search_topics" to JsonSchema.obj("query" to JsonSchema.string(), "after" to integer(), "before" to integer(),
                "offset" to integer(), "limit" to integer(), required = listOf("query")),
            "read_topic" to JsonSchema.obj("id" to JsonSchema.string(), "offset" to integer(), "limit" to integer(), required = listOf("id")),
            "memory_overview" to JsonSchema.obj("after" to integer(), "before" to integer(), "offset" to integer(), required = emptyList()),
            "read_memory_context" to JsonSchema.obj("id" to JsonSchema.string(), "before" to integer(), "after" to integer(), required = listOf("id")),
            "search_memory" to JsonSchema.obj("speaker" to JsonSchema.string(), "query" to JsonSchema.string(), "after" to integer(), "before" to integer(),
                "offset" to integer(), "limit" to integer(), required = listOf("query")),
            "read_memory" to JsonSchema.obj("id" to JsonSchema.string(), "offset" to integer(), "limit" to integer(), required = listOf("id")),
            "search_notes" to JsonSchema.obj("query" to JsonSchema.string(),
                "offset" to integer(), "limit" to integer(), required = listOf("query")),
            "read_note" to JsonSchema.obj("id" to JsonSchema.string(), "offset" to integer(), "limit" to integer(), required = listOf("id")),
            "apply_changes" to JsonSchema.obj("key" to JsonSchema.string(), "changes" to JsonSchema.array(change)),
            "set_reminder" to JsonSchema.obj("key" to JsonSchema.string(), "id" to JsonSchema.string(),
                "revision" to integer(), "reminderTime" to JsonSchema.string()),
            "undo_changes" to JsonSchema.obj("change_id" to JsonSchema.string()),
            "list_changes" to JsonSchema.obj("offset" to integer(), required = emptyList()),
            "recall_conversation" to JsonSchema.obj("query" to JsonSchema.string(), "offset" to integer(),
                "event_position" to integer(), "character_offset" to integer(), required = emptyList()),
            "update_task" to JsonSchema.obj("goal" to JsonSchema.string(), "progress" to strings(), "remaining" to strings(), "note_ids" to strings()),
            "ask_user" to JsonSchema.obj("question" to JsonSchema.string()),
            "finish" to JsonSchema.obj("message" to JsonSchema.string()),
            "cancel_task" to JsonSchema.obj("message" to JsonSchema.string())).onEach { (name, schema) ->
                if (name in com.locusable.admh.domain.query.QueryWindow.searchTools) schema.getJSONObject("properties")
                    .put("time_scope", JsonSchema.string("default", "explicit", "inherit", "all", "recent_days", "recent_weeks", "this_week", "last_week"))
                    .put("after", integer()).put("before", integer()).put("count", integer())
            }.filterKeys { includeInternal || it !in setOf("finish", "cancel_task", "update_task") }
    }

    fun request(config: AiConfig, history: JSONArray, now: Long, zone: String, queryContext: JSONObject = JSONObject()): JSONObject = JSONObject()
        .put("model", config.model.trim()).put("store", false).put("max_output_tokens", 8192)
        .put("tools", JSONArray(schemas().map { (name, schema) -> JSONObject().put("type", "function").put("name", name)
            .put("parameters", schema).put("strict", false) }))
        .put("tool_choice", "auto").put("parallel_tool_calls", false).put("include", JSONArray().put("reasoning.encrypted_content"))
        .put("instructions", AppPrompts.Agents.chat(com.locusable.admh.AppLanguage.generationInstructions(), queryContext.toString(), skills(now, zone, queryContext).catalog()))
        .put("input", AgentTranscript.modelInput(history))

    fun skills(now: Long, zone: String, queryContext: JSONObject = JSONObject()) = com.locusable.admh.skill.SkillRegistry(listOf(
        com.locusable.admh.skill.SkillDefinition("memory-assistant", AppPrompts.Skills.description("memory-assistant"), AppPrompts.Skills.memoryAssistant(java.time.Instant.ofEpochMilli(now).atZone(java.time.ZoneId.of(zone)).toString(), queryContext.toString())), com.locusable.admh.application.intake.DateTimeSkill.definition))

    fun decode(body: String): JSONObject {
        val response = JSONObject(body)
        require(response.optString("status") == "completed") { "模型输出未完成；没有执行截断参数" }
        val items = response.getJSONArray("output")
        val calls = JSONArray()
        for (index in 0 until items.length()) {
            val item = items.getJSONObject(index)
            if (item.optString("type") != "function_call") continue
            val arguments = runCatching { JSONObject(item.getString("arguments")) }.getOrElse {
                JSONObject().put("_argumentError", "工具参数必须为完整JSON对象")
            }
            calls.put(ToolCall(item.getString("call_id"), item.getString("name"), arguments).toJson())
        }
        if (calls.length() == 0) {
            val message = ResponsesOutput.outputText(body)
            val id = java.util.UUID.randomUUID().toString()
            val arguments = JSONObject().put("message", message)
            calls.put(ToolCall(id, "finish", arguments).toJson())
            // Preserve the provider output (including reasoning), then journal the implicit finish.
            items.put(JSONObject().put("type", "function_call").put("call_id", id).put("name", "finish").put("arguments", arguments.toString()))
        }
        return JSONObject().put("calls", calls).put("items", items)
    }
}
