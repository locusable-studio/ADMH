package com.locusable.admh.application.intake

import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolSpec
import com.locusable.admh.application.agent.SkillTool
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeProtocol {
    private val descriptions = mapOf(
        "read_session" to "按日志位置分页读取会话原文。",
        "submit" to "提交带有输入原文证据的卡片事项。",
        "search" to "搜索可能相关的已有卡片。",
        "read" to "按 ID 读取已有卡片的完整内容。",
        "show_cards" to "向用户展示本轮已经查到的卡片。",
        "clarify" to "向用户询问缺少的必要信息。",
        "cancel" to "取消本次录入。",
        "acknowledge" to "确认收到消息并结束本次录入。",
        "complete" to "结束已经执行的任务。",
    )

    fun tools(): List<ToolSpec> {
        val draft = JSONObject(IntakeMemoryExtractionTool.outputSchema.toString())
        draft.put("anyOf", draft.remove("oneOf"))
        val entry = JsonSchema.obj(
            "evidence" to JsonSchema.array(JsonSchema.string()),
            "intent" to IntentTool.outputSchema,
            "operation" to JsonSchema.string("create", "update", "complete"),
            "memoryId" to JsonSchema.string(), "reference" to JsonSchema.string(),
            "draft" to draft, "patch" to CardMutationTool.outputSchema,
            required = listOf("evidence", "intent", "operation"))
        return listOf(SkillTool.spec()) + linkedMapOf(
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
            "complete" to JsonSchema.obj()).map { (name, schema) ->
            ToolSpec(name, schema, descriptions.getValue(name))
        }
    }

    fun command(request: JSONObject): JSONObject = request
        .put("tools", JSONArray(tools().map(ToolSpec::responsesSchema)))
        .put("parallel_tool_calls", false)
        .put("tool_choice", "auto")
        .put("include", JSONArray().put("reasoning.encrypted_content"))

}
