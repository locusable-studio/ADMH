package com.locusable.cuip.domain.card

import java.time.ZoneId
import org.json.JSONObject

internal object CardPatchApplier {
    fun apply(target: JSONObject, patch: JSONObject): List<CardChange> {
        val changes = mutableListOf<CardChange>()
        fun describe(label: String?, before: String, after: String) {
            if (before != after) changes += CardChange(label, ChangedValue.Text(before), ChangedValue.Text(after))
        }
        val title = target.optString("reminderText").ifBlank { target.optString("text") }
        if (target.optString("category") == "note" && (patch.has("text") || patch.has("textEdits"))) {
            val before = target.optString("noteText").ifBlank { target.optString("text") }
            val after = if (patch.has("textEdits")) NoteText.edit(before, patch)
                else patch.getString("text")
            NoteText.validate(after, before)
            require(before != after) { "正文没有实际变化，请核对修改内容" }
            if (patch.has("textEdits")) {
                val edits = patch.getJSONArray("textEdits")
                for (index in 0 until edits.length()) {
                    val edit = edits.getJSONObject(index)
                    describe(null, edit.getString("before"), edit.getString("after"))
                }
            } else describe(null, before, after)
            if (!target.has("sourceText")) target.put("sourceText", target.optString("text"))
            target.put("text", after).put("noteText", after)
        }
        if (patch.has("itemLocations")) {
            val items = target.getJSONArray("items")
            val locations = patch.getJSONArray("itemLocations")
            for (index in 0 until locations.length()) {
                val update = locations.getJSONObject(index)
                val matches = (0 until items.length()).map { items.getJSONObject(it) }
                    .filter { !it.optBoolean("archived") && it.getString("name") == update.getString("name") }
                require(matches.size == 1) { "物品对象不唯一，请重新确认" }
                val item = matches.single()
                describe(item.getString("name"), item.optString("location"), update.getString("location"))
                item.put("location", update.getString("location"))
            }
        }
        if (patch.has("ledgerEntry")) {
            require(target.optString("category") == "ledger")
            val before = LedgerEntry.fromJson(target.getJSONObject("ledgerEntry"))
            val after = LedgerEntry.fromJson(patch.getJSONObject("ledgerEntry"))
            describe(title, before.amountLabel, after.amountLabel)
            if (before.people != after.people) describe(title, before.people.joinToString("、"), after.people.joinToString("、"))
            if (before.items != after.items) describe(title, before.items.joinToString("、"), after.items.joinToString("、"))
            target.put("ledgerEntry", after.toJson())
        }
        if (patch.has("measurementEntry")) {
            val before = MeasurementEntry.fromJson(target.getJSONObject("measurementEntry"))
            val after = MeasurementEntry.fromJson(patch.getJSONObject("measurementEntry"))
            require(before.metric == after.metric) { "数值更新不能替换指标" }
            describe(before.metric, before.quantity, after.quantity)
            target.put("measurementEntry", after.toJson())
        }
        for (key in listOf("text", "reminderText", "reminderAt")) {
            if (!patch.has(key) || (key == "text" && target.optString("category") == "note")) continue
            if (key == "reminderAt") {
                val zone = target.optString("zoneId", ZoneId.systemDefault().id)
                val before = if (target.optString("reminderState") == "scheduled") target.optLong(key) else 0L
                val after = patch.getLong(key)
                if (before != after) changes += CardChange(title, ChangedValue.Time(before, zone), ChangedValue.Time(after, zone))
            } else {
                describe(title, target.optString(key), patch.getString(key))
            }
            target.put(key, patch.get(key))
        }
        if (patch.has("text") && target.optString("category") == "todo" && !patch.has("reminderText")) {
            describe(title, target.optString("reminderText"), patch.getString("text"))
            target.put("reminderText", patch.getString("text"))
        }
        require(changes.isNotEmpty()) { "提交内容与当前记录相同，没有实际修改，请核对修改字段" }
        if (patch.has("reminderAt")) target.put("reminderState", "scheduled")
        return changes.distinct()
    }
}
