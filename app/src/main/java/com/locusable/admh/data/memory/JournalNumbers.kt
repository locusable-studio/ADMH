package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase

internal enum class JournalId(val prefix: String, val table: String) {
    SOURCE("S","ambient_memory"),
    BLOCK("B","block"),
    PAGE("P","page"),
    CATEGORY("C","journal_category"),
    SPEAKER("V","speaker_profile"),
    SESSION("A","recording_session");

    fun codes(db: SQLiteDatabase, keys: Collection<String>): Map<String,String> = buildMap {
        for (batch in keys.distinct().chunked(500)) {
            val marks = batch.joinToString(",") { "?" }
            db.rawQuery("SELECT record_key,ID FROM $table WHERE record_key IN ($marks)",batch.toTypedArray()).use { rows ->
                while (rows.moveToNext()) put(rows.getString(0),prefix + rows.getLong(1))
            }
        }
    }
}
