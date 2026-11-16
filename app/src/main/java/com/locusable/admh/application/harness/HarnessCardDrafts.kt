package com.locusable.admh.application.harness

import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.LedgerEntry
import com.locusable.admh.domain.card.MeasurementEntry
import com.locusable.admh.domain.card.NoteText
import com.locusable.admh.domain.card.normalizeReminderTitle
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal object HarnessCardDrafts {
    fun editable(record: CardRecord): JSONObject? {
        val suggestedTime = record.suggestedReminderAt ?: record.reminderAt
        val data = when (record.category) {
            "todo" -> JSONObject().put("content", record.todoTitle)
                .put("due_at", suggestedTime?.let { Instant.ofEpochMilli(it).atZone(ZoneId.of(record.zoneId)).toOffsetDateTime().toString() } ?: JSONObject.NULL)
                .put("needs_confirmation", suggestedTime == null).put("time_complete", suggestedTime != null)
            "item" -> JSONObject().put("items", JSONArray(record.items.filterNot { it.archived }.map {
                JSONObject().put("name", it.name).put("location", it.location)
            }))
            "measurement" -> JSONObject().put("entry", record.measurementEntry?.toJson() ?: return null)
            "ledger" -> JSONObject().put("entry", record.ledgerEntry?.toJson()?.put("amount_text", record.ledgerEntry.amount) ?: return null)
            else -> return null
        }
        return JSONObject().put("category", record.category).put("data", data)
    }

    fun todo(data: JSONObject, evidence: String, previous: CardRecord?): JSONObject {
        val content = normalizeReminderTitle(data.getString("content")).trim()
        NoteText.validate(content, evidence)
        require(content.length <= 100_000) { "待办内容过长" }
        val due = if (data.isNull("due_at")) null else try {
            OffsetDateTime.parse(data.getString("due_at")).toInstant().toEpochMilli()
        } catch (_: Exception) { error("due_at须为带时区偏移的ISO-8601时间，无明确时间请填null") }
        require(due == null || due > 0) { "建议时间无效" }
        val old = previous?.takeIf { it.category == "todo" }
        if (due != null && due != (old?.suggestedReminderAt ?: old?.reminderAt)) {
            val quotes = data.optJSONObject("time_evidence")
            val date = quotes?.optJSONArray("date") ?: JSONArray()
            val time = quotes?.optJSONArray("time") ?: JSONArray()
            val relative = quotes?.optJSONArray("relative") ?: JSONArray()
            val phrase = data.optString("time_phrase").trim()
            val quoted = listOf(date, time, relative).flatMap { values -> (0 until values.length()).map { values.getString(it) } }
            val supported = if (quotes == null) phrase.isNotBlank() && evidence.contains(phrase)
                else quoted.all { it.isNotBlank() && evidence.contains(it) } &&
                    (relative.length() > 0 || (date.length() > 0 && time.length() > 0))
            require(data.getBoolean("time_complete") && !data.getBoolean("needs_confirmation") && supported) {
                "新建议时间需要完整time_evidence或time_phrase原文依据；没有明确时间时due_at填null，仍可保存待办"
            }
        }
        return JSONObject().put("category", "todo").put("aiState", "ready").put("aiError", "")
            .put("reminderText", content).put("suggestedReminderAt", due ?: 0)
            .put("reminderAt", old?.reminderAt ?: 0).put("reminderState", old?.reminderState ?: "none")
            .put("items", JSONArray()).put("ledgerEntry", JSONObject.NULL).put("measurementEntry", JSONObject.NULL)
            .put("timeEvidence", data.optJSONObject("time_evidence") ?: JSONObject.NULL)
    }

    fun body(draft: JSONObject): String = when (draft.getString("category")) {
        "todo" -> draft.getString("reminderText")
        "item" -> draft.getJSONArray("items").let { items -> (0 until items.length()).joinToString("\n") {
            items.getJSONObject(it).let { item -> "${item.getString("name")}：${item.getString("location")}" }
        } }
        "measurement" -> MeasurementEntry.fromJson(draft.getJSONObject("measurementEntry")).let { "${it.metric}：${it.quantity}" }
        "ledger" -> LedgerEntry.fromJson(draft.getJSONObject("ledgerEntry")).let {
            (listOf("${it.typeLabel}：${it.amountLabel}") + it.people + it.items).joinToString("\n")
        }
        else -> error("未知卡片类型")
    }
}
