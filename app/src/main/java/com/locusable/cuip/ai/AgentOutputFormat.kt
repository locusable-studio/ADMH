package com.locusable.cuip.ai

import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.ClassifyAndExtractSkill
import com.locusable.cuip.agent.skill.ClarificationSkill
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.agent.skill.SkillSchema
import org.json.JSONArray
import org.json.JSONObject

internal object AgentOutputFormat {
    private fun schemas(): Map<String, JSONObject> {
        val draft = JSONObject(ClassifyAndExtractSkill.outputSchema.toString())
        draft.put("anyOf", draft.remove("oneOf"))
        val entry = SkillSchema.obj(
            "evidence" to SkillSchema.array(SkillSchema.string()),
            "intent" to ResolveIntentSkill.outputSchema,
            "operation" to SkillSchema.string("create", "update", "complete", "archive"),
            "memoryId" to SkillSchema.string(), "reference" to SkillSchema.string(),
            "draft" to draft, "patch" to CardMutationSkill.outputSchema,
            required = listOf("evidence", "intent", "operation"))
        return linkedMapOf(
            "submit" to SkillSchema.obj("entries" to SkillSchema.array(entry)),
            "search" to SkillSchema.obj("query" to SkillSchema.string(),
                "offset" to JSONObject().put("type", "integer").put("minimum", 0), required = listOf("query")),
            "read" to SkillSchema.obj("id" to SkillSchema.string()),
            "show_cards" to SkillSchema.obj("ids" to SkillSchema.array(SkillSchema.string()),
                "answer" to SkillSchema.string(), required = listOf("ids")),
            "clarify" to ClarificationSkill.outputSchema,
            "cancel" to SkillSchema.obj(),
            "acknowledge" to SkillSchema.obj(),
            "complete" to SkillSchema.obj())
    }

    fun command(config: AiConfig, request: JSONObject): JSONObject = request
        .put("tools", JSONArray(schemas().map { (name, schema) ->
            JSONObject().put("type", "function").put("name", name).put("parameters", schema)
                .put("strict", false)
        }))
        .put("parallel_tool_calls", false)
        .put("tool_choice", if (config.supportsThinking && config.thinkingEnabled) "auto" else "required")
        .put("include", JSONArray().put("reasoning.encrypted_content"))

    fun readCommand(body: String): String {
        val response = JSONObject(body)
        require(response.optString("status") == "completed") { "模型输出未完成，不能执行截断的工具参数" }
        val output = response.getJSONArray("output")
        val calls = (0 until output.length()).map { output.getJSONObject(it) }.filter { it.optString("type") == "function_call" }
        if (calls.size != 1) return JSONObject().put("tool", if (calls.isEmpty()) "_response" else "_parallel")
            .put("_responseItems", output).toString()
        val call = calls.single()
        val name = call.getString("name")
        val arguments = runCatching { JSONObject(call.getString("arguments")) }.getOrElse {
            JSONObject().put("_argumentError", "工具参数必须为合法JSON对象，请修复后重新调用")
        }
        val callId = call.getString("call_id")
        require(callId.isNotBlank())
        return arguments.put("tool", name).put("_callId", callId).put("_responseItems", output).toString()
    }

    fun apply(config: AiConfig, request: JSONObject, name: String, schema: JSONObject): JSONObject =
        request.put("text", JSONObject().put("format", JSONObject()
            .put("type", "json_schema").put("strict", false).put("name", name).put("schema", schema)))
}
