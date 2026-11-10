package com.locusable.cuip.domain.card

import com.locusable.cuip.domain.memory.CardMemory
import java.time.OffsetDateTime
import org.json.JSONObject

internal data class TodoExtraction(val content: String, val dueAt: Long?, val needsConfirmation: Boolean, val repairIssue: String = "")

internal object CardExtractionParser {
    fun parseMeasurement(output: String, original: String): MeasurementEntry? {
        val json = JSONObject(output.trim()).optJSONObject("entry") ?: return null
        return runCatching { MeasurementEntry.fromJson(json) }
            .getOrNull()?.takeIf { it.hasEvidence(original) }
    }

    fun parseLedger(output: String, original: String, memory: CardMemory? = null): LedgerEntry {
        val result = JSONObject(output.trim())
        require(!result.has("entries") && result.opt("entry") is JSONObject) { "账本需要唯一一笔交易及明确的金额和收支类型，原文已保留" }
        val json = result.getJSONObject("entry")
        val entry = LedgerEntry.fromJson(json)
        require(json.get("amount_text") is String)
        val evidence = json.getString("amount_text").trim()
        require(hasCompleteAmountEvidence(original, evidence)) { "金额缺少原文依据" }
        require(entry.people.all { original.contains(it) || it in memory?.ledgerPeople.orEmpty() } &&
            entry.items.all { original.contains(it) || it in memory?.ledgerItems.orEmpty() }) { "关联人或物品缺少原文或引用依据" }
        require(ledgerAmountFromText(evidence)?.compareTo(java.math.BigDecimal(entry.amount)) == 0) { "金额与原文不一致或表达不明确" }
        return entry
    }

    fun parseItems(output: String, original: String, memory: CardMemory? = null): List<ItemLocation> {
        val array = JSONObject(output.trim()).getJSONArray("items")
        require(array.length() in 0..20) { "未能提取明确的物品，原文已保留" }
        return (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            require(item.opt("name") is String && item.opt("location") is String) { "物品信息格式不正确" }
            val name = item.getString("name").trim()
            val location = item.getString("location").trim()
            require(name.isNotBlank() && name.length <= 200 &&
                (original.contains(name) || name in memory?.itemNames.orEmpty())) { "物品名称缺少原文或引用依据" }
            require(location.length <= 400 && (location.isEmpty() || original.contains(location))) { "存放位置缺少原文依据" }
            val canonical = memory?.itemNames?.singleOrNull()?.takeIf { name.length >= 2 && it.contains(name) }
            ItemLocation(canonical ?: name, location)
        }.distinct()
    }

    fun parseExtraction(output: String, original: String, now: Long = System.currentTimeMillis()): TodoExtraction {
        val json = JSONObject(output.trim())
        require(json.opt("content") is String) { "提醒内容格式不正确" }
        val content = normalizeReminderTitle(json.getString("content"))
        require(content.isNotBlank() && content.length <= 400) { "提醒内容格式不正确" }
        val confirmation = json.get("needs_confirmation")
        require(confirmation is Boolean) { "提醒时间状态不正确" }
        val phrase = json.optString("time_phrase").trim()
        val complete = json.opt("time_complete") == true
        val dueAt = if (json.isNull("due_at")) null else runCatching {
            OffsetDateTime.parse(json.getString("due_at")).toInstant().toEpochMilli()
        }.getOrNull()
        val parts = json.optJSONObject("time_evidence")
        fun quotes(field: String): List<String> = parts?.optJSONArray(field)?.let { values ->
            (0 until values.length()).map { values.getString(it) }
        }.orEmpty()
        val date = quotes("date")
        val time = quotes("time")
        val relative = quotes("relative")
        val evidence = if (parts == null) phrase.isNotEmpty() && original.contains(phrase)
            else (date + time + relative).all { it.isNotBlank() && original.contains(it) } &&
                (relative.isNotEmpty() || (date.isNotEmpty() && time.isNotEmpty()))
        val repairIssue = if (!confirmation && complete) when {
            !evidence -> "时间依据不完整或不在原文中。请按各轮原话修复time_evidence，不要向用户重复索取已提供的信息"
            dueAt == null -> "due_at格式不合法或缺失。请根据已提供的时间修复ISO-8601时间"
            dueAt <= now -> "due_at不晚于发言时间。核对每轮相对日期及用户意图，不要自动顺延"
            else -> ""
        } else ""
        val certain = !confirmation && complete && evidence && dueAt != null && dueAt > now
        return TodoExtraction(content, if (certain) dueAt else null, !certain, repairIssue)
    }
}
