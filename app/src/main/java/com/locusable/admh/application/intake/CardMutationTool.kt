package com.locusable.admh.application.intake

import com.locusable.admh.domain.card.MeasurementEntry
import com.locusable.admh.domain.card.NoteText
import com.locusable.admh.domain.memory.CardMemory
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.application.agent.ResultTool
import com.locusable.admh.tools.ToolValidationException
import org.json.JSONObject

internal data class MutationInput(val source: String, val operation: String, val patch: JSONObject, val target: CardMemory?)

internal object CardMutationTool : ResultTool<MutationInput, JSONObject> {
    override val id = "mutate_card"
    override val skill = com.locusable.admh.skill.SkillDefinition(id, "依据原话与当前版本准备卡片修改或完成操作", """
        修改、完成分别输出operation=update、complete，提供memoryId、reference及patch，不提供draft。
        目标必须来自search或read且唯一，引用原文指代；对象不明确用clarify，不任取候选，也不以新建笔记代替操作。
        笔记局部修改使用textEdits（before为旧文唯一片段、after为用户新片段），保留其余正文；只有明确全文重写才用text，摘要禁止整篇覆盖。
        物品位置修改提供itemLocations，仅列出目标物品及新位置；数值修改提供完整measurementEntry，保留指标，禁止仅改text。
        账目修改提供完整ledgerEntry（amount、direction、currency、people、items），保留未要求改变的字段；禁止只改原文。召回textTruncated时先read获取完整正文再修改。
        改日期保留时刻，complete仅用于待办，complete的patch为空。这里只生成操作草稿，授权和落库由程序处理。
        修改提醒时间用patch.reminderTime提供带UTC偏移的ISO-8601日期时间，不计算Unix毫秒。根据当前发言时间理解相对日期，保留未要求改变的原时间部分；原时间从search返回的reminder读取，不能从createdAt猜测。原卡片没有时间且用户也未补齐时，用clarify询问缺失部分，不能默认补齐。
    """.trimIndent())
    override val outputSchema = JsonSchema.obj(
        "text" to JsonSchema.string(), "reminderText" to JsonSchema.string(),
        "reminderAt" to JSONObject().put("type", "integer"), "reminderState" to JsonSchema.string("scheduled"),
        "reminderTime" to JsonSchema.string(),
        "textEdits" to JsonSchema.array(JsonSchema.obj("before" to JsonSchema.string(), "after" to JsonSchema.string())),
        "itemLocations" to JsonSchema.array(JsonSchema.obj("name" to JsonSchema.string(), "location" to JsonSchema.string())),
        "ledgerEntry" to JsonSchema.obj("amount" to JsonSchema.string(), "direction" to JsonSchema.string("income", "expense"),
            "currency" to JsonSchema.string(), "people" to JsonSchema.array(JsonSchema.string()), "items" to JsonSchema.array(JsonSchema.string())),
        "measurementEntry" to JsonSchema.obj("metric" to JsonSchema.string(), "value" to JsonSchema.string(), "unit" to JsonSchema.string()),
        required = emptyList())

    override suspend fun execute(input: MutationInput): JSONObject {
        val target = input.target ?: throw ToolValidationException(id, "memoryId", "操作已有卡片必须先检索并指定唯一对象")
        JsonSchema.validate(id, outputSchema, input.patch, "patch")
        val patch = JSONObject(input.patch.toString())
        if (patch.has("reminderTime")) {
            if (patch.has("reminderAt")) throw ToolValidationException(id, "patch.reminderTime", "只提供reminderTime，不能同时指定毫秒时间")
            val at = try { java.time.OffsetDateTime.parse(patch.getString("reminderTime")).toInstant().toEpochMilli() }
                catch (_: java.time.DateTimeException) { throw ToolValidationException(id, "patch.reminderTime", "需要合法的ISO-8601时间，包含日期、时刻和UTC偏移") }
            patch.remove("reminderTime")
            patch.put("reminderAt", at)
        }
        validate(input.source, input.operation, patch, target)
        return JSONObject().put("category", "note").put("operation", input.operation).put("patch", patch).apply {
            if (patch.has("reminderAt")) put("resolvedReminderTime", java.time.Instant.ofEpochMilli(patch.getLong("reminderAt"))
                .atZone(java.time.ZoneId.of(target.zoneId)).toOffsetDateTime().toString())
        }
    }

    fun validate(source: String, operation: String, patch: JSONObject, target: CardMemory) {
        if (operation !in setOf("update", "complete")) throw ToolValidationException(id, "operation", "未知操作")
        JsonSchema.validate(id, outputSchema, patch, "patch")
        require(operation != "complete" || target.category == "todo")
        require(patch.keys().asSequence().all { it in setOf("text", "reminderText", "reminderAt", "reminderState", "itemLocations", "measurementEntry", "textEdits", "ledgerEntry") })
        require(operation == "update" || patch.length() == 0)
        if (operation == "update") {
            require(patch.length() > 0)
            if (target.category == "ledger") require(patch.has("ledgerEntry")) { "账目修改必须提供ledgerEntry，不能只改正文" }
            if (patch.has("ledgerEntry")) {
                require(target.category == "ledger")
                com.locusable.admh.domain.card.LedgerEntry.fromJson(patch.getJSONObject("ledgerEntry"))
            }
            if (patch.has("textEdits")) {
                require(!target.textTruncated) { "请先read读取完整笔记后再修改" }
                require(target.category == "note")
                NoteText.edit(target.text, patch, source)
            }
            if (patch.has("text")) {
                require(!target.textTruncated) { "请先read读取完整正文，禁止用截断内容覆盖全文" }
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
            if (patch.has("reminderAt")) {
                require(target.category == "todo") { "只有待办卡片支持提醒时间" }
                require(patch.getLong("reminderAt") > System.currentTimeMillis()) { "提醒时间必须晚于当前时间，请核对日期、时区和时间单位；使用reminderTime传入ISO-8601时间" }
            }
            if (patch.has("reminderState")) require(patch.getString("reminderState") == "scheduled" && patch.has("reminderAt"))
        }
    }
}
