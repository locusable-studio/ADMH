package com.locusable.cuip.agent.skill

import com.locusable.cuip.domain.card.MeasurementEntry
import com.locusable.cuip.domain.card.NoteText
import com.locusable.cuip.domain.memory.CardMemory
import org.json.JSONObject

internal data class MutationInput(val source: String, val operation: String, val patch: JSONObject, val target: CardMemory?)

internal object CardMutationSkill : IntakeSkill<MutationInput, JSONObject> {
    override val id = "mutate_card"
    override val instructions = """
        修改、完成、归档分别输出operation=update、complete、archive，提供memoryId、reference及patch，不提供draft。
        目标必须来自search且唯一，引用原文指代；对象不明确用clarify，不任取候选，也不以新建笔记代替操作。
        笔记局部修改使用textEdits（before为旧文唯一片段、after为用户新片段），保留其余正文；只有明确全文重写才用text，摘要禁止整篇覆盖。
        物品位置修改提供itemLocations，仅列出目标物品及新位置；数值修改提供完整measurementEntry，保留指标，禁止仅改text。
        改日期保留时刻，complete仅用于待办，complete/archive的patch为空。这里只生成操作草稿，授权和落库由程序处理。
    """.trimIndent()
    override val outputSchema = SkillSchema.obj(
        "text" to SkillSchema.string(), "reminderText" to SkillSchema.string(),
        "reminderAt" to JSONObject().put("type", "integer"), "reminderState" to SkillSchema.string("scheduled"),
        "textEdits" to SkillSchema.array(SkillSchema.obj("before" to SkillSchema.string(), "after" to SkillSchema.string())),
        "itemLocations" to SkillSchema.array(SkillSchema.obj("name" to SkillSchema.string(), "location" to SkillSchema.string())),
        "measurementEntry" to SkillSchema.obj("metric" to SkillSchema.string(), "value" to SkillSchema.string(), "unit" to SkillSchema.string()),
        required = emptyList())

    override suspend fun execute(input: MutationInput): JSONObject {
        val target = input.target ?: throw SkillFailure(id, "memoryId", "操作已有卡片必须先检索并指定唯一对象")
        validate(input.source, input.operation, input.patch, target)
        return JSONObject().put("category", "note").put("operation", input.operation).put("patch", input.patch)
    }

    fun validate(source: String, operation: String, patch: JSONObject, target: CardMemory) {
        if (operation !in setOf("update", "complete", "archive")) throw SkillFailure(id, "operation", "未知操作")
        SkillSchema.validate(id, outputSchema, patch, "patch")
        require(operation != "complete" || target.category == "todo")
        require(patch.keys().asSequence().all { it in setOf("text", "reminderText", "reminderAt", "reminderState", "itemLocations", "measurementEntry", "textEdits") })
        require(operation == "update" || patch.length() == 0)
        if (operation == "update") {
            require(patch.length() > 0)
            if (patch.has("textEdits")) {
                require(target.category == "note")
                NoteText.edit(target.text, patch, source)
            }
            if (patch.has("text")) {
                require(!target.textTruncated) { "召回正文仅为摘要，必须使用textEdits局部替换，禁止用摘要覆盖全文" }
                NoteText.validate(patch.getString("text"), target.text + source)
            }
            if (target.category == "measurement") require(patch.has("measurementEntry")) { "数值更新必须修改 measurementEntry，不能只改正文" }
            if (patch.has("measurementEntry")) {
                require(target.category == "measurement")
                val value = MeasurementEntry.fromJson(patch.getJSONObject("measurementEntry"))
                require(value.metric == target.measurement?.metric) { "更新必须保留目标指标，不得替换成其他对象" }
                require(value.hasEvidence(source)) { "新数值和单位必须有本次原文依据" }
            }
            if (target.category == "item") require(patch.has("itemLocations")) { "物品位置修改必须提供 itemLocations，不能只改正文" }
            if (patch.has("itemLocations")) {
                require(target.category == "item")
                val locations = patch.getJSONArray("itemLocations")
                require(locations.length() > 0)
                val names = mutableSetOf<String>()
                for (index in 0 until locations.length()) {
                    val item = locations.getJSONObject(index)
                    val name = item.getString("name")
                    val location = item.getString("location")
                    require(name in target.itemNames && names.add(name)) { "位置修改必须指向召回卡片中的唯一物品" }
                    require(location.isNotBlank() && source.contains(location)) { "新位置必须有本次原文依据" }
                }
            }

            for (field in listOf("text", "reminderText")) if (patch.has(field)) require(patch.getString(field).isNotBlank())
            if (patch.has("reminderText")) require(target.category == "todo")
            if (patch.has("reminderAt")) require(target.category == "todo" && patch.getLong("reminderAt") > System.currentTimeMillis())
            if (patch.has("reminderState")) require(patch.getString("reminderState") == "scheduled" && patch.has("reminderAt"))
        }
    }
}
