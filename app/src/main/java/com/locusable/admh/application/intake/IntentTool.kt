package com.locusable.admh.application.intake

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
    override val skill = com.locusable.admh.skill.SkillDefinition(id, "识别用户最新录入目标、保存类型与修改意图", """
        user回答要结合上一条assistant问题解释。“是的”“确认”是对该问题的肯定，不是要保存的正文；若此前操作已完成，不得重复执行。卡片内容不包含对话控制词，原文审计覆盖与正文提取分开。
        先结合全部对话识别最新用户要求。每个entry输出intent={"mode":"auto|new|update","category":"auto|note|todo|item|ledger|measurement","quote":"用户明确指令的逐字原话"}。
        mode和category不是auto时quote必须有原文依据。明确“保存为某类型”优先于自动分类，默认new，不能擅自覆盖同名旧卡；只有明确要求修改已有卡才用update。
        “现在”或同名本身不代表覆盖。只有用户明确修改/替换意图，或本次上下文已经唯一指向正在修改的卡片时，才检索并update；其他独立状态陈述默认新建。
        多轮中“直接保存”表示结束当前录入，结合之前内容保存，不把命令另建一张卡。明确指定类型时不能继续追问其他类型的字段。
        未指定类型且要求直接保存时，若其他类型缺少必填事实，保存现有内容为note，不编造日期、金额、数值。明确数值类型却没有实际数值时，只澄清缺少的必填事实。
    """.trimIndent())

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
