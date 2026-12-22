package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

// Run once in SQLiteOpenHelper's upgrade transaction. Keep foreign keys enabled throughout.
internal fun SQLiteDatabase.migrateJournalCategories() {
    // Capture the affected days while the old values and their timestamps still exist.
    execSQL("""INSERT OR IGNORE INTO journal_dirty
        SELECT occurred_at FROM block WHERE kind IN ('ledger','measurement','item')""")
    execSQL("""DELETE FROM journal_summary WHERE EXISTS (
        SELECT 1 FROM block WHERE occurred_at >= day_start AND occurred_at < day_end
        AND kind IN ('ledger','measurement','item'))""")
    execSQL("DELETE FROM block WHERE kind IN ('ledger','measurement')")
    execSQL("CREATE TEMP TABLE item_ids AS SELECT id FROM block WHERE kind='item'")
    execSQL("""UPDATE block SET kind='note',body=CASE WHEN trim(body)='' THEN value
        WHEN instr(body,value)>0 THEN body ELSE value||char(10)||body END,
        revision=revision+1 WHERE kind='item'""")

    // Dropping the parent cascades to its dependants. Restore them before enabling indexing triggers.
    val blockColumns = "id,occurred_at,kind,title,body,parent_id,done,revision"
    val dependants = listOf("block_reference","block_page","block_source","block_link_pending")
    for (name in listOf("page_add","page_edit","page_remove")) execSQL("DROP TRIGGER block_link_$name")
    execSQL("CREATE TEMP TABLE saved_block AS SELECT rowid AS original_row,$blockColumns FROM block")
    for (table in dependants) execSQL("CREATE TEMP TABLE saved_$table AS SELECT * FROM $table")
    execSQL("DROP TABLE block")
    createBlockTable()
    execSQL("INSERT INTO block(rowid,$blockColumns) SELECT original_row,$blockColumns FROM saved_block")
    execSQL("DROP TABLE saved_block")
    for (table in dependants) {
        execSQL("INSERT INTO $table SELECT * FROM saved_$table")
        execSQL("DROP TABLE saved_$table")
    }
    createSummaryTriggers()
    createBlockVectorTriggers()
    createBlockLinkTriggers()
    createJournalCategories()
    execSQL("INSERT INTO block_category SELECT id,'items','agent' FROM item_ids")
    execSQL("DROP TABLE item_ids")
    migrateCategoryHistory()
    check(rawQuery("PRAGMA foreign_key_check",null).use { !it.moveToFirst() })
}

private fun SQLiteDatabase.migrateCategoryHistory() {
    val ids = rawQuery("SELECT id FROM journal_change",null).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getLong(0)) }
    }
    compileStatement("SELECT scope FROM journal_change WHERE id=?").use { readScope ->
        compileStatement("SELECT '['||previous||','||applied||']' FROM journal_change WHERE id=?").use { readChanges ->
            for (id in ids) {
                readScope.bindLong(1,id)
                val scope = JSONObject(readScope.simpleQueryForString())
                    .put("categories",JSONArray()).put("category_contents",false).put("category_blocks",JSONArray())
                if (scope.getJSONArray("blocks").length()==0) {
                    execSQL("UPDATE journal_change SET scope=? WHERE id=?",arrayOf<Any>(scope.toString(),id))
                    continue
                }
                readChanges.bindLong(1,id)
                val changes = JSONArray(readChanges.simpleQueryForString())
                val before = changes.getJSONObject(0)
                val after = changes.getJSONObject(1)
                before.migrateBlockRows()
                after.migrateBlockRows()
                execSQL("UPDATE journal_change SET scope=?,previous=?,applied=? WHERE id=?",
                    arrayOf<Any>(scope.toString(),before.toString(),after.toString(),id))
            }
        }
    }
}

private fun JSONObject.migrateBlockRows() {
    val rows = getJSONArray("block")
    val categories = JSONArray()
    val removed = mutableSetOf<String>()
    for (i in rows.length()-1 downTo 0) {
        val row = rows.getJSONArray(i)
        when (row.getString(2)) {
            "ledger","measurement" -> {
                removed.add(row.getString(0))
                rows.remove(i)
                continue
            }
            "item" -> {
                val body = row.getString(4)
                val location = row.getString(6)
                row.put(2,"note")
                row.put(4,when {
                    body.isBlank() -> location
                    location in body -> body
                    else -> location+"\n"+body
                })
                row.put(9,row.getLong(9)+1)
                categories.put(JSONArray(listOf(row.getString(0),"items","agent")))
            }
        }
        row.remove(7)
        row.remove(6)
    }
    if (removed.isNotEmpty()) {
        for (i in 0 until rows.length()) {
            val row = rows.getJSONArray(i)
            if (row.optString(5) in removed) row.put(5,JSONObject.NULL)
        }
        for (table in listOf("block_source","block_page","block_reference","children")) {
            val links = optJSONArray(table) ?: continue
            for (i in links.length()-1 downTo 0) {
                val link = links.getJSONArray(i)
                if (link.getString(0) in removed || (table=="block_reference" || table=="children") && link.getString(1) in removed)
                    links.remove(i)
            }
        }
    }
    val children = remove("children")
    put("block_category",JSONArray(List(categories.length(),categories::getJSONArray).asReversed()))
    if (children!=null) put("children",children)
}
