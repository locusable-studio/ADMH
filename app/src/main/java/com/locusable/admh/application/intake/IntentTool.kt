package com.locusable.admh.application.intake

import com.locusable.admh.prompts.AppPrompts

import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.ResultTool
import com.locusable.admh.tools.ToolValidationException
import org.json.JSONObject

internal data class IntentInput(val source: String, val output: JSONObject)
internal data class SaveIntent(val mode: String, val category: String, val quote: String) {
    fun toJson() = JSONObject().put("mode", mode).put("category", category).put("quote", quote)
}

internal object IntentTool : ResultTool<IntentInput, SaveIntent> {
    override val id = "resolve_intent"
    override val outputSchema = JsonSchema.obj(
        "mode" to JsonSchema.string("auto", "new", "update"),
        "category" to JsonSchema.string("auto", "note", "todo", "item", "ledger", "measurement"),
        "quote" to JsonSchema.string())
    override val skill = com.locusable.admh.skill.SkillDefinition(id, AppPrompts.Skills.description(id), AppPrompts.Skills.intent())

    fun validateDraft(draft: JSONObject) {
        val intent = draft.optJSONObject("intent") ?: return
        val operation = draft.optString("operation", "create")
        when (intent.getString("mode")) {
            "new" -> require(operation == "create") { "用户要求新建保存，不能更新旧卡片" }
            "update" -> require(operation == "update") { "用户要求修改，不能新建代替" }
        }
        val category = intent.getString("category")
        if (operation == "create" && category != "auto") require(draft.getString("category") == category) {
            "必须按用户指定的类型保存，不能自行重新分类"
        }
    }

    override suspend fun execute(input: IntentInput): SaveIntent {
        JsonSchema.validate(id, outputSchema, input.output, "intent")
        val result = SaveIntent(input.output.getString("mode"), input.output.getString("category"), input.output.getString("quote"))
        if (result.mode != "auto" || result.category != "auto") {
            if (result.quote.isBlank() || !input.source.contains(result.quote))
                throw ToolValidationException(id, "intent.quote", "保存意图必须引用用户明确要求，不能自行假设")
        }
        return result
    }
}
