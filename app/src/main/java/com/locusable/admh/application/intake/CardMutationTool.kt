package com.locusable.admh.application.intake

import com.locusable.admh.prompts.AppPrompts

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
    override val skill = com.locusable.admh.skill.SkillDefinition(id, AppPrompts.Skills.description(id), AppPrompts.Skills.cardMutation())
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
                require(target.category == "todo" && target.reminderState !in setOf("done", "completed")) {
                    "只有未完成的待办可以设置提醒时间"
                }
                require(patch.getLong("reminderAt") > System.currentTimeMillis()) { "提醒时间必须晚于当前时间，请核对日期、时区和时间单位；使用reminderTime传入ISO-8601时间" }
            }
            if (patch.has("reminderState")) require(patch.getString("reminderState") == "scheduled" && patch.has("reminderAt"))
        }
    }
}
