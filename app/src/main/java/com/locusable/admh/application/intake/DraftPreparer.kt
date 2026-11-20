package com.locusable.admh.application.intake

import android.content.Context
import com.locusable.admh.domain.card.MemoryExtractionParser
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.NoteText
import com.locusable.admh.domain.memory.CardMemory
import com.locusable.admh.symbols.SymbolMatcher
import org.json.JSONObject

internal object DraftPreparer {
    suspend fun prepare(context: Context, record: CardRecord, draft: JSONObject,
        conversation: String? = null, memory: CardMemory? = null): JSONObject {
        require(draft.optString("aiError").isBlank()) { "草稿不能包含处理错误" }
        val category = draft.getString("category")
        require(category in setOf("note", "todo", "item", "ledger", "measurement")) { "未知草稿类别" }
        if (category == "todo") {
            val data = draft.getJSONObject("data")
            require(data.opt("time_complete") is Boolean) { "time_complete缺失或类型错误，请根据原文修复草稿，不要要求用户重复回答" }
            if (data.has("time_evidence")) {
                val evidence = data.getJSONObject("time_evidence")
                for (field in listOf("date", "time", "relative")) {
                    val quotes = evidence.getJSONArray(field)
                    for (index in 0 until quotes.length()) {
                        val quote = quotes.get(index)
                        require(quote is String && quote.isNotBlank() && record.text.contains(quote)) {
                            "time_evidence.${field}必须是用户原文中的非空片段，请修复依据"
                        }
                    }
                }
            }
        }
        val noteParts = if (category == "note") draft.optJSONObject("data")?.optJSONArray("contentParts") else null
        require(category != "note" || conversation == null || noteParts != null) {
            "多轮笔记必须用contentParts选择要保存的正文，不能将确认回答和保存指令拼进正文"
        }
        val noteText = noteParts?.let { parts ->
            require(parts.length() in 1..50)
            var end = 0
            (0 until parts.length()).map { index ->
                val part = parts.getString(index)
                require(part.isNotBlank())
                val start = record.text.indexOf(part, end)
                require(start >= 0) { "笔记正文必须按原文顺序引用，不能改写或重复" }
                end = start + part.length
                part
            }.joinToString("\n").also { NoteText.validate(it, record.text) }
        }
        val turns = conversation?.let { org.json.JSONArray(it) }
        val referenceTime = turns?.takeIf { it.length() > 0 }?.getJSONObject(turns.length() - 1)?.getLong("at") ?: record.createdAt
        val extraction = if (category == "todo") MemoryExtractionParser.parseExtraction(
            draft.getJSONObject("data").toString(), record.text, referenceTime).also {
                require(it.repairIssue.isBlank()) { it.repairIssue }
            } else null
        val items = if (category == "item") MemoryExtractionParser.parseItems(
            draft.getJSONObject("data").toString(), record.text, memory).also {
                require(it.any { item -> item.location.isNotBlank() }) { "物品草稿缺少明确位置，请修正分类或补充依据" }
            } else emptyList()
        val measurement = if (category == "measurement") requireNotNull(MemoryExtractionParser.parseMeasurement(
            draft.getJSONObject("data").toString(), record.text)) { "数值草稿缺少原文依据，请修正分类或字段" } else null
        val ledger = if (category == "ledger") MemoryExtractionParser.parseLedger(
            draft.getJSONObject("data").toString(), record.text, memory) else null
        val symbols = SymbolMatcher.match(context, items.map { it.name })
        val resolvedItems = items.mapIndexed { index, item -> item.copy(symbol = symbols[index]) }
        return JSONObject().put("category", category).put("aiState", "ready").put("aiError", "")
                .apply { if (category == "note") put("noteText", noteText ?: record.text) }
                .put("ledgerEntry", ledger?.toJson() ?: org.json.JSONObject.NULL)
                .put("measurementEntry", measurement?.toJson() ?: org.json.JSONObject.NULL)
                .put("timeEvidence", if (category == "todo") draft.getJSONObject("data").optJSONObject("time_evidence") ?: JSONObject.NULL else JSONObject.NULL)
                .put("reminderText", extraction?.content ?: "")
                .put("reminderAt", extraction?.dueAt ?: 0)
                .put("items", org.json.JSONArray().apply { resolvedItems.forEach { item ->
                    put(org.json.JSONObject().put("name", item.name).put("location", item.location).put("symbol", item.symbol))
                } })
                .put("reminderState", if (category != "todo") "none" else if (extraction?.dueAt != null) "scheduled" else "needs_time")
    }
}
