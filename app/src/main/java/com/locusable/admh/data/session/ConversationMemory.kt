package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.settings.StoragePreferences

internal object ConversationMemory {
    const val MAX_LENGTH = 500

    // through covers only complete events; offset counts Unicode code points consumed from
    // the next event's content (also the indexing convention used by SQLite substr).
    data class Snapshot(val text: String, val through: Long, val revision: Long, val offset: Int = 0)

    /** No coroutine mutex: callers such as SessionStore.execute already own it and a DB transaction. */
    private inline fun <T> SQLiteDatabase.atomic(block: SQLiteDatabase.() -> T): T =
        if (inTransaction()) block() else inTransaction(block)

    private fun snapshot(db: SQLiteDatabase): Snapshot? = db.rawQuery(
        "SELECT text, through_position, revision, content_offset FROM conversation_memory WHERE id = 1", null,
    ).use { if (it.moveToFirst()) Snapshot(it.getString(0), it.getLong(1), it.getLong(2), it.getInt(3)) else null }

    private fun database(context: Context): SQLiteDatabase {
        val db = RecordingDatabase.get(context).writableDatabase
        if (snapshot(db) == null) db.atomic {
            if (snapshot(this) == null) {
                // The row itself is the migration marker. Its insertion participates in the caller's
                // transaction, is safe to repeat after rollback, and never changes/deletes the JSON.
                val legacy = StoragePreferences.get(context, "chat-long-term-memory")
                synchronized(legacy) {
                    execSQL("""INSERT OR IGNORE INTO conversation_memory
                        (id, text, through_position, revision, rejected_through, rejection_count)
                        VALUES (1, ?, ?, ?, ?, ?)""", arrayOf(
                        legacy.getString("text", "").orEmpty(), legacy.getLong("through", 0),
                        legacy.getLong("revision", 0),
                        if (legacy.contains("rejectedBatch")) legacy.getLong("rejectedBatch", 0) else null,
                        legacy.getInt("rejectionCount", 0),
                    ))
                }
            }
        }
        return db
    }

    fun read(context: Context): Snapshot = checkNotNull(snapshot(database(context)))

    fun fits(text: String): Boolean = text.codePointCount(0, text.length) <= MAX_LENGTH

    fun replace(context: Context, revision: Long, text: String?, through: Long? = null, offset: Int? = null): Boolean {
        if (offset != null) require(offset >= 0)
        val db = database(context)
        return db.atomic {
            val current = checkNotNull(snapshot(this))
            if (current.revision != revision) return@atomic false
            if (text != null) require(fits(text))
            val cursor = maxOf(current.through, through ?: current.through)
            val nextOffset = when {
                through != null && through < current.through -> current.offset
                offset != null -> offset
                cursor > current.through -> 0
                else -> current.offset
            }
            if ((text == null || current.text == text) && current.through == cursor && current.offset == nextOffset)
                return@atomic true
            execSQL("""UPDATE conversation_memory SET text = ?, through_position = ?, content_offset = ?,
                revision = revision + 1, rejected_through = NULL, rejected_offset = 0,
                rejection_count = 0, rejection_error = NULL WHERE id = 1""",
                arrayOf(text ?: current.text, cursor, nextOffset))
            true
        }
    }
}
