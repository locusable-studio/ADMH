package com.locusable.cuip.agent

import com.locusable.cuip.agent.skill.CardMutationSkill
import com.locusable.cuip.agent.skill.ResolveIntentSkill
import com.locusable.cuip.domain.card.CardExtractionParser
import com.locusable.cuip.domain.card.LedgerEntry
import com.locusable.cuip.domain.card.MeasurementEntry
import com.locusable.cuip.domain.memory.CardMemory
import org.json.JSONArray
import org.json.JSONObject

internal data class IntakeVerdict(val completion: String, val issue: String, val detail: String = "", val question: String = "") {
    val feedback: String get() = detail.ifBlank { IntakeReview.issues.getValue(issue) }
    fun toJson() = JSONObject().put("completion", completion).put("issue", issue).put("feedback", feedback).put("question", question)
}

internal object IntakeReview {
    val issues = linkedMapOf(
        "none" to "无问题",
        "intent" to "尚未明确卡片任务，需要澄清记录或操作目的",
        "missing" to "存在未正确表达的信息，请重新检查原文和各事项",
        "split" to "事项拆分或合并不合理，请调整拆分并保留必要上下文",
        "category" to "事项类别或操作意图不正确，请重新判断",
        "facts" to "字段存在无原文依据、错误或重复的信息，请依据原文修正",
        "time" to "提醒时间有歧义，需要明确日期或时间",
        "amount" to "金额或收支方向有歧义，需要补充交易信息",
        "reference" to "人物、物品或指代不明确，需要补充对应对象",
        "other" to "信息仍不明确，需要补充说明",
    )

    fun enforceRequiredTime(verdict: IntakeVerdict, drafts: List<JSONObject>): IntakeVerdict =
        if (verdict.completion == "complete" && drafts.any {
            it.optString("category") == "todo" && it.optString("reminderState") == "needs_time"
        }) IntakeVerdict("continue", "time", "验收结论与草稿矛盾：时间尚未成功提取。先检查全部对话并修复草稿；仅原文确实缺少必要时间信息才澄清") else verdict

    fun validate(source: String, drafts: List<JSONObject>, memories: Map<String, CardMemory> = emptyMap(), maxDrafts: Int = 12) {
        require(drafts.isNotEmpty() && drafts.size <= maxDrafts)
        val targets = mutableSetOf<String>()
        var offset = 0
        drafts.forEach { draft ->
            val text = draft.getString("text")
            require(text.isNotBlank() && source.startsWith(text, offset)) { "草稿原文存在遗漏、改写或重复" }
            require(draft.getInt("sourceStart") == offset && draft.getInt("sourceEnd") == offset + text.length)
            offset += text.length
            require(draft.optString("aiState", "ready") == "ready") { "存在未完成的草稿" }
            require(draft.optString("aiError").isBlank()) { "草稿含有未解决的处理错误，请修复后再提交" }
            ResolveIntentSkill.validateDraft(draft)
            val operation = draft.optString("operation", "create")
            require(operation in setOf("create", "update", "complete", "archive"))
            if (operation != "create") {
                val target = requireNotNull(memories[draft.getJSONObject("memoryReference").getString("id")])
                require(targets.add(target.id)) { "同一卡片的操作请合并后再提交" }
                CardMutationSkill.validate(text, operation, draft.getJSONObject("patch"), target)
            }
            val memory = draft.optJSONObject("memoryReference")?.let { requireNotNull(memories[it.getString("id")]) }
            when (draft.getString("category")) {
                "note" -> Unit
                "ledger" -> LedgerEntry.fromJson(draft.getJSONObject("ledgerEntry"))
                "measurement" -> require(MeasurementEntry.fromJson(draft.getJSONObject("measurementEntry")).hasEvidence(text))
                "item" -> require(CardExtractionParser.parseItems(JSONObject().put("items", draft.getJSONArray("items")).toString(), text, memory).any { it.location.isNotBlank() })
                "todo" -> {
                    require(draft.getString("reminderText").isNotBlank())
                    val state = draft.getString("reminderState")
                    require(state in setOf("scheduled", "needs_time"))
                    require(if (state == "scheduled") draft.getLong("reminderAt") > 0 else draft.optLong("reminderAt") == 0L)
                }
                else -> error("未知草稿类别")
            }
        }
        require(source.substring(offset).isBlank()) { "还有原文未处理" }
    }

    fun fingerprint(drafts: List<JSONObject>): String {
        fun canonical(value: Any?): String = when (value) {
            is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { JSONObject.quote(it) + ":" + canonical(value.get(it)) }
            is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
            is String -> JSONObject.quote(value)
            else -> value?.toString() ?: "null"
        }
        val fields = listOf("operation", "patch", "intent", "noteText", "text", "category", "ledgerEntry", "measurementEntry", "items", "reminderText", "reminderAt", "reminderState", "timeEvidence", "aiError", "memoryReference")
        return canonical(JSONArray(drafts.map { draft -> JSONObject().apply { fields.forEach { if (draft.has(it)) put(it, draft.get(it)) } } }))
    }

    fun unresolved(source: String, drafts: List<JSONObject>, verdict: IntakeVerdict, message: String = if (verdict.completion == "clarify") "需要补充信息：${verdict.feedback}" else "自动整理未完成，原文已保留，请稍后重试"): List<JSONObject> = listOf(
        JSONObject().put("text", source).put("category", "note").put("aiState", if (verdict.completion == "clarify") "needs_confirmation" else "error")
            .put("aiError", message).put("intakeReview", verdict.toJson()).put("proposedDrafts", JSONArray(drafts))
            .put("reminderAt", 0).put("reminderState", "none")
    )
}
