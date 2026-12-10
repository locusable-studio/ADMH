package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.inTransaction

internal object ConversationMemory {
    const val MAX_LENGTH = 500

    data class Snapshot(val text: String, val revision: Long)

    private fun snapshot(db: SQLiteDatabase): Snapshot = db.rawQuery(
        "SELECT text, revision FROM conversation_memory WHERE id = 1", null,
    ).use { if (it.moveToFirst()) Snapshot(it.getString(0), it.getLong(1)) else Snapshot("", 0) }

    fun read(context: Context): Snapshot = snapshot(RecordingDatabase.get(context).readableDatabase)

    fun fits(text: String): Boolean = text.codePointCount(0, text.length) <= MAX_LENGTH

    fun replace(context: Context, revision: Long, text: String): Boolean {
        val db = RecordingDatabase.get(context).writableDatabase
        fun write(): Boolean {
            val current = snapshot(db)
            if (current.revision != revision) return false
            require(fits(text))
            if (current.text == text) return true
            db.execSQL("""INSERT INTO conversation_memory(id, text, through_position, revision) VALUES (1, ?, 0, ?)
                ON CONFLICT(id) DO UPDATE SET text=excluded.text, revision=excluded.revision""",
                arrayOf(text, revision + 1))
            return true
        }
        return if (db.inTransaction()) write() else db.inTransaction { write() }
    }
}
