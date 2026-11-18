package com.locusable.admh.application.intake

import com.locusable.admh.domain.memory.CardMemory
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.ResultTool
import com.locusable.admh.tools.ToolValidationException
import org.json.JSONArray
import org.json.JSONObject

internal data class ExtractionInput(
    val source: String,
    val output: JSONObject,
    val memory: CardMemory?,
    val prepare: suspend (String, JSONObject, CardMemory?) -> JSONObject,
)

internal object CardExtractionTool : ResultTool<ExtractionInput, JSONObject> {
    override val id = "classify_extract"
    override val skill = com.locusable.admh.skill.SkillDefinition(id, "依据用户原文准备笔记、待办、物品、收支和数值卡片", """
        拆分、分类、字段提取合并执行，输出entry.draft。显式类型优先，补充属于同一事项，保存指令不单独建卡。
        entry.evidence只选择与当前事项有关的用户原文片段，允许跨轮次，不要求覆盖整段对话。每个entry都必须输出intent，自动判断时mode/category为auto、quote为空。
        note的contentParts按顺序引用需保存的原文，排除控制指令，不改写、不重复转义。其他类型只提取有依据的字段。
        仅当前目标所需的必填事实缺失时用clarify，不能编造结构化字段；多轮已补齐的事实无需重复追问。用户未指定类型且明确要求直接保存时，遵循意图规则将现有内容保存为note，不再为其他类型补问字段。
    """.trimIndent())
    private val strings = JsonSchema.array(JsonSchema.string())
    private val boolean = JSONObject().put("type", "boolean")
    private val dataSchemas = mapOf(
        "note" to JsonSchema.obj("contentParts" to strings, required = emptyList()),
        "todo" to JsonSchema.obj(
            "content" to JsonSchema.string(),
            "due_at" to JSONObject().put("type", JSONArray(listOf("string", "null"))),
            "needs_confirmation" to boolean, "time_complete" to boolean,
            "time_evidence" to JsonSchema.obj("date" to strings, "time" to strings, "relative" to strings),
            "time_phrase" to JsonSchema.string(),
            required = listOf("content", "due_at", "needs_confirmation", "time_complete")),
        "item" to JsonSchema.obj("items" to JsonSchema.array(JsonSchema.obj(
            "name" to JsonSchema.string(), "location" to JsonSchema.string()))),
        "measurement" to JsonSchema.obj("entry" to JsonSchema.obj(
            "metric" to JsonSchema.string(), "value" to JsonSchema.string(), "unit" to JsonSchema.string())),
        "ledger" to JsonSchema.obj("entry" to JsonSchema.obj(
            "amount" to JsonSchema.string(), "amount_text" to JsonSchema.string(),
            "direction" to JsonSchema.string("income", "expense"), "currency" to JsonSchema.string(),
            "people" to strings, "items" to strings)),
    )
    private val draftSchemas = dataSchemas.mapValues { (category, data) -> JsonSchema.obj(
        "category" to JsonSchema.string(category), "data" to data) }
    override val outputSchema = JSONObject().put("oneOf", JSONArray(draftSchemas.values.toList()))

    fun validateBatch(source: String, entries: JSONArray) {
        if (entries.length() !in 1..12) throw ToolValidationException(id, "entries", "一次提交必须包含1到12项")
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: throw ToolValidationException(id, "entries[$index]", "事项必须为对象")
            try { com.locusable.admh.application.intake.SourceEvidence.text(entry, source) }
            catch (error: IllegalArgumentException) { throw ToolValidationException(id, "entries[$index].evidence", error.message ?: "缺少原文依据") }
            if (entry.opt("intent") !is JSONObject) throw ToolValidationException(IntentTool.id, "entries[$index].intent", "每个事项必须提供结构化意图")
        }

    }

    override suspend fun execute(input: ExtractionInput): JSONObject {
        val category = input.output.opt("category")
        val schema = draftSchemas[category] ?: throw ToolValidationException(id, "draft.category", "未知或缺少卡片类型")
        JsonSchema.validate(id, schema, input.output, "draft")
        return input.prepare(input.source, input.output, input.memory).also {
            if (it.optString("category") != category) throw ToolValidationException(id, "draft.category", "提取结果类型与提交类型不一致")
        }
    }
}
