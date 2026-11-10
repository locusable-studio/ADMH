package com.locusable.cuip.agent.skill

import com.locusable.cuip.domain.memory.CardMemory
import org.json.JSONArray
import org.json.JSONObject

internal data class ExtractionInput(
    val source: String,
    val output: JSONObject,
    val memory: CardMemory?,
    val prepare: suspend (String, JSONObject, CardMemory?) -> JSONObject,
)

internal object ClassifyAndExtractSkill : IntakeSkill<ExtractionInput, JSONObject> {
    override val id = "classify_extract"
    override val instructions = """
        拆分、分类、字段提取合并执行，输出entry.draft。显式类型优先，补充属于同一事项，保存指令不单独建卡。
        entries.text按顺序逐字覆盖全部原文。每个entry都必须输出intent，自动判断时mode/category为auto、quote为空。
        note的contentParts按顺序引用需保存的原文，排除控制指令，不改写、不重复转义。其他类型只提取有依据的字段。
        信息不够时用clarify，不能编造结构化字段；多轮已补齐的事实无需重复追问。
    """.trimIndent()
    private val strings = SkillSchema.array(SkillSchema.string())
    private val boolean = JSONObject().put("type", "boolean")
    private val dataSchemas = mapOf(
        "note" to SkillSchema.obj("contentParts" to strings, required = emptyList()),
        "todo" to SkillSchema.obj(
            "content" to SkillSchema.string(),
            "due_at" to JSONObject().put("type", JSONArray(listOf("string", "null"))),
            "needs_confirmation" to boolean, "time_complete" to boolean,
            "time_evidence" to SkillSchema.obj("date" to strings, "time" to strings, "relative" to strings),
            "time_phrase" to SkillSchema.string(),
            required = listOf("content", "due_at", "needs_confirmation", "time_complete")),
        "item" to SkillSchema.obj("items" to SkillSchema.array(SkillSchema.obj(
            "name" to SkillSchema.string(), "location" to SkillSchema.string()))),
        "measurement" to SkillSchema.obj("entry" to SkillSchema.obj(
            "metric" to SkillSchema.string(), "value" to SkillSchema.string(), "unit" to SkillSchema.string())),
        "ledger" to SkillSchema.obj("entry" to SkillSchema.obj(
            "amount" to SkillSchema.string(), "amount_text" to SkillSchema.string(),
            "direction" to SkillSchema.string("income", "expense"), "currency" to SkillSchema.string(),
            "people" to strings, "items" to strings)),
    )
    private val draftSchemas = dataSchemas.mapValues { (category, data) -> SkillSchema.obj(
        "category" to SkillSchema.string(category), "data" to data) }
    override val outputSchema = JSONObject().put("oneOf", JSONArray(draftSchemas.values.toList()))

    fun validateBatch(source: String, entries: JSONArray) {
        if (entries.length() !in 1..12) throw SkillFailure(id, "entries", "一次提交必须包含1到12项")
        var offset = 0
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: throw SkillFailure(id, "entries[$index]", "事项必须为对象")
            val text = entry.opt("text")
            if (text !is String || text.isBlank() || !source.startsWith(text, offset))
                throw SkillFailure(id, "entries[$index].text", "原文片段遗漏、改写或重复，必须按顺序逐字覆盖")
            if (entry.opt("intent") !is JSONObject) throw SkillFailure(ResolveIntentSkill.id, "entries[$index].intent", "每个事项必须提供结构化意图")
            offset += text.length
        }
        if (source.substring(offset).isNotBlank()) throw SkillFailure(id, "entries", "提交未覆盖全部原文")
    }

    override suspend fun execute(input: ExtractionInput): JSONObject {
        val category = input.output.opt("category")
        val schema = draftSchemas[category] ?: throw SkillFailure(id, "draft.category", "未知或缺少卡片类型")
        SkillSchema.validate(id, schema, input.output, "draft")
        return input.prepare(input.source, input.output, input.memory).also {
            if (it.optString("category") != category) throw SkillFailure(id, "draft.category", "提取结果类型与提交类型不一致")
        }
    }
}
