package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.settings.StoragePreferences

internal object ConversationMemory {
    const val MAX_LENGTH = 500
    private const val PAGE_CHARACTERS = 24_000
    private const val PAGE_EVENTS = 40

    // through covers only complete events; offset counts Unicode code points consumed from
    // the next event's content (also the indexing convention used by SQLite substr).
    data class Snapshot(val text: String, val through: Long, val revision: Long, val offset: Int = 0)
    data class Batch(val through: Long, val transcript: String, val externalContext: Boolean, val offset: Int = 0)
    data class Rejection(val through: Long, val offset: Int, val attempts: Int, val error: String?)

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

    fun rejection(context: Context): Rejection? = database(context).rawQuery("""
        SELECT rejected_through, rejected_offset, rejection_count, rejection_error
        FROM conversation_memory WHERE id = 1 AND rejected_through IS NOT NULL
    """.trimIndent(), null).use {
        if (it.moveToFirst()) Rejection(it.getLong(0), it.getInt(1), it.getInt(2), it.getString(3)) else null
    }

    fun blocked(context: Context): Boolean = (rejection(context)?.attempts ?: 0) >= 3

    /** Explicit retry hook; does not modify the summary or consume any input. */
    fun resetRejections(context: Context) {
        database(context).execSQL("""UPDATE conversation_memory SET rejected_through = NULL,
            rejected_offset = 0, rejection_count = 0, rejection_error = NULL WHERE id = 1""")
    }

    fun recordRejection(context: Context, revision: Long, batch: Long, offset: Int = 0, error: String? = null): Int? {
        val db = database(context)
        return db.atomic {
            if (checkNotNull(snapshot(this)).revision != revision) return@atomic null
            // Count failures at the unchanged input checkpoint, not just one batch endpoint:
            // new journal entries / a larger enqueue target must not reset the retry budget.
            val old = rawQuery("SELECT rejection_count FROM conversation_memory WHERE id = 1", null).use {
                check(it.moveToFirst())
                it.getInt(0)
            }
            val count = minOf(old + 1, 3)
            execSQL("""UPDATE conversation_memory SET rejected_through = ?, rejected_offset = ?,
                rejection_count = ?, rejection_error = ? WHERE id = 1""", arrayOf(batch, offset, count, error))
            count
        }
    }

    fun latestPosition(db: SQLiteDatabase): Long =
        db.rawQuery("SELECT COALESCE(MAX(position), 0) FROM harness_event", null).use {
            it.moveToFirst()
            it.getLong(0)
        }

    suspend fun batch(context: Context, after: Long, through: Long, offset: Int = 0): Batch? = SessionStore.locked(context) { db ->
        require(offset >= 0)
        var last = after
        var nextOffset = offset
        var characters = 0
        val lines = mutableListOf<String>()
        val sessions = mutableSetOf<String>()
        val first = db.rawQuery("SELECT MIN(position) FROM harness_event WHERE position > CAST(? AS INTEGER)",
            arrayOf(after.toString())).use { it.moveToFirst(); it.getLong(0) }
        db.rawQuery("""
            SELECT e.position, e.session_id, s.closed_at, json_extract(e.payload, '$.role'),
                substr(json_extract(e.payload, '$.content'),
                    CASE WHEN e.position = CAST(? AS INTEGER) THEN CAST(? AS INTEGER) ELSE 1 END, $PAGE_CHARACTERS),
                length(json_extract(e.payload, '$.content'))
            FROM harness_event e JOIN harness_session s ON s.id = e.session_id
            WHERE e.position > CAST(? AS INTEGER) AND e.position <= CAST(? AS INTEGER)
            ORDER BY e.position LIMIT $PAGE_EVENTS
        """.trimIndent(), arrayOf(first.toString(), (offset + 1).toString(), after.toString(), through.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                // A single global cursor must not cross any open session, even if a later,
                // interleaved session is already closed. It will be retried after closure.
                if (cursor.isNull(2)) break
                val position = cursor.getLong(0)
                val role = cursor.getString(3)
                val content = cursor.getString(4).orEmpty()
                if ((role == "user" || role == "assistant") && cursor.getLong(5) > 0) {
                    val prefix = if (role == "user") "USER: " else "ASSISTANT: "
                    val separator = if (lines.isEmpty()) 0 else 2
                    val available = PAGE_CHARACTERS - characters - separator - prefix.length
                    if (available < 2 && content.isNotEmpty()) break
                    var end = minOf(content.length, maxOf(available, 0))
                    // SQL bounds the fetched chunk too, so multi-megabyte messages never have
                    // to fit inside a CursorWindow. Bound model input by UTF-16 characters.
                    if (end < content.length && end > 0 && Character.isHighSurrogate(content[end - 1]) &&
                        Character.isLowSurrogate(content[end])) end--
                    lines.add(prefix + content.substring(0, end))
                    characters += separator + prefix.length + end
                    sessions.add(cursor.getString(1))
                    val consumed = nextOffset + content.codePointCount(0, end)
                    if (consumed < cursor.getLong(5)) {
                        nextOffset = consumed
                        break
                    }
                }
                last = position
                nextOffset = 0
            }
        }
        if (last == after && nextOffset == offset) return@locked null
        val external = Regex("^(?:web[_-]?|deepseek[_-]?search|search|fetch|browse|http|curl|wget)", RegexOption.IGNORE_CASE)
        val externalContext = sessions.any { session ->
            db.rawQuery("""
                SELECT c.name FROM harness_call c JOIN harness_run r ON r.id = c.run_id WHERE r.session_id = ?
            """.trimIndent(), arrayOf(session)).use { cursor ->
                generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }
                    .any { external.containsMatchIn(it) || it.startsWith("mcp_") }
            }
        }
        Batch(last, lines.joinToString("\n\n"), externalContext, nextOffset)
    }
}
