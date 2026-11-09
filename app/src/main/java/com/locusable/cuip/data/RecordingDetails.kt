package com.locusable.cuip.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

internal val recordingDetailKeys = setOf("items", "ledgerEntry", "measurementEntry")

internal fun SQLiteDatabase.createRecordingDetails() {
    execSQL("""
        CREATE TABLE item_location (
            source_id TEXT NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
            owner_id TEXT NOT NULL, position INTEGER NOT NULL,
            name TEXT NOT NULL, location TEXT NOT NULL, archived INTEGER NOT NULL, symbol TEXT NOT NULL,
            PRIMARY KEY(source_id, owner_id, position)
        )
    """.trimIndent())
    execSQL("""
        CREATE TABLE ledger_entry (
            source_id TEXT NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
            owner_id TEXT NOT NULL, amount TEXT NOT NULL, direction TEXT NOT NULL, currency TEXT NOT NULL,
            PRIMARY KEY(source_id, owner_id)
        )
    """.trimIndent())
    execSQL("""
        CREATE TABLE ledger_label (
            source_id TEXT NOT NULL, owner_id TEXT NOT NULL, kind TEXT NOT NULL,
            position INTEGER NOT NULL, label TEXT NOT NULL,
            PRIMARY KEY(source_id, owner_id, kind, position),
            FOREIGN KEY(source_id, owner_id) REFERENCES ledger_entry(source_id, owner_id) ON DELETE CASCADE
        )
    """.trimIndent())
    execSQL("""
        CREATE TABLE measurement_entry (
            source_id TEXT NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
            owner_id TEXT NOT NULL, metric TEXT NOT NULL, value TEXT NOT NULL, unit TEXT NOT NULL,
            PRIMARY KEY(source_id, owner_id)
        )
    """.trimIndent())
}

internal fun SQLiteDatabase.saveRecordingDetails(id: String, root: JSONObject) {
    val args = arrayOf(id)
    delete("item_location", "source_id = ?", args)
    delete("ledger_entry", "source_id = ?", args)
    delete("measurement_entry", "source_id = ?", args)
    val owners = detailOwners(id, root)
    for ((owner, entry) in owners) {
        entry.optJSONArray("items")?.let { items ->
            for (position in 0 until items.length()) {
                val item = items.optJSONObject(position) ?: continue
                execSQL("INSERT INTO item_location VALUES (?, ?, ?, ?, ?, ?, ?)", arrayOf(
                    id, owner, position, item.optString("name"), item.optString("location"),
                    if (item.optBoolean("archived")) 1 else 0, item.optString("symbol", "inventory_2"),
                ))
            }
        }
        entry.optJSONObject("ledgerEntry")?.let { ledger ->
            execSQL("INSERT INTO ledger_entry VALUES (?, ?, ?, ?, ?)", arrayOf(
                id, owner, ledger.optString("amount"), ledger.optString("direction"), ledger.optString("currency"),
            ))
            for (kind in listOf("people", "items")) {
                val labels = ledger.optJSONArray(kind) ?: continue
                for (position in 0 until labels.length()) {
                    val label = labels.opt(position) as? String ?: continue
                    execSQL("INSERT INTO ledger_label VALUES (?, ?, ?, ?, ?)", arrayOf(id, owner, kind, position, label))
                }
            }
        }
        entry.optJSONObject("measurementEntry")?.let { measurement ->
            execSQL("INSERT INTO measurement_entry VALUES (?, ?, ?, ?, ?)", arrayOf(
                id, owner, measurement.optString("metric"), measurement.optString("value"), measurement.optString("unit"),
            ))
        }
    }
}

internal fun SQLiteDatabase.readRecordingDetails(id: String, root: JSONObject) {
    val owners = detailOwners(id, root)
    val args = arrayOf(id)
    fun query(table: String, order: String? = null, row: (JSONObject, Cursor) -> Unit) {
        this.query(table, null, "source_id = ?", args, null, null, order).use { cursor ->
            while (cursor.moveToNext()) owners[cursor.getString(1)]?.let { row(it, cursor) }
        }
    }
    val categories = owners.values.map { it.optString("category") }.toSet()
    if ("item" in categories) query("item_location", "owner_id, position") { entry, c ->
        val items = entry.optJSONArray("items") ?: JSONArray().also { entry.put("items", it) }
        items.put(JSONObject().put("name", c.getString(3)).put("location", c.getString(4))
            .put("archived", c.getInt(5) != 0).put("symbol", c.getString(6)))
    }
    if ("ledger" in categories) {
        query("ledger_entry") { entry, c ->
            entry.put("ledgerEntry", JSONObject().put("amount", c.getString(2)).put("direction", c.getString(3))
                .put("currency", c.getString(4)).put("people", JSONArray()).put("items", JSONArray()))
        }
        query("ledger_label", "owner_id, kind, position") { entry, c ->
            entry.getJSONObject("ledgerEntry").getJSONArray(c.getString(2)).put(c.getString(4))
        }
    }
    if ("measurement" in categories) query("measurement_entry") { entry, c ->
        entry.put("measurementEntry", JSONObject().put("metric", c.getString(2))
            .put("value", c.getString(3)).put("unit", c.getString(4)))
    }
}

private fun detailOwners(id: String, root: JSONObject): Map<String, JSONObject> = buildMap {
    put(id, root)
    root.optJSONArray("cards")?.let { cards ->
        for (position in 0 until cards.length()) {
            val card = cards.getJSONObject(position)
            put(card.getString("id"), card)
        }
    }
}
