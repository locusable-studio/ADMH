package com.locusable.admh.data.session

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.settings.StoragePreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

internal object ConversationMemory {
    const val MAX_LENGTH = 500

    data class Snapshot(val text: String, val through: Long, val revision: Long)
    data class Batch(val through: Long, val transcript: String, val externalContext: Boolean)

    private fun preferences(context: Context) = StoragePreferences.get(context, "chat-long-term-memory")
    private fun snapshot(preferences: SharedPreferences) = Snapshot(
        preferences.getString("text", "").orEmpty(), preferences.getLong("through", 0), preferences.getLong("revision", 0),
    )

    fun read(context: Context): Snapshot = preferences(context).let { synchronized(it) { snapshot(it) } }

    fun observe(context: Context) = callbackFlow {
        val preferences = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(read(context)) }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(read(context))
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    fun fits(text: String): Boolean = text.codePointCount(0, text.length) <= MAX_LENGTH

    fun replace(context: Context, revision: Long, text: String?, through: Long? = null): Boolean {
        val preferences = preferences(context)
        return synchronized(preferences) {
            val current = snapshot(preferences)
            if (current.revision != revision) return@synchronized false
            if (text != null) require(fits(text))
            val cursor = maxOf(current.through, through ?: current.through)
            if ((text == null || current.text == text) && current.through == cursor) return@synchronized true
            preferences.edit().putString("text", text ?: current.text).putLong("through", cursor)
                .putLong("revision", current.revision + 1).remove("rejectedBatch").remove("rejectionCount").apply()
            true
        }
    }

    fun recordRejection(context: Context, revision: Long, batch: Long): Int? {
        val preferences = preferences(context)
        return synchronized(preferences) {
            if (snapshot(preferences).revision != revision) return@synchronized null
            val count = if (preferences.getLong("rejectedBatch", -1) == batch)
                preferences.getInt("rejectionCount", 0) + 1 else 1
            preferences.edit().putLong("rejectedBatch", batch).putInt("rejectionCount", count).apply()
            count
        }
    }

    fun latestPosition(db: SQLiteDatabase): Long =
        db.rawQuery("SELECT COALESCE(MAX(position), 0) FROM harness_event", null).use {
            it.moveToFirst()
            it.getLong(0)
        }

    suspend fun batch(context: Context, after: Long, through: Long): Batch? = SessionStore.locked(context) { db ->
        val range = arrayOf(after.toString(), through.toString())
        val session = db.rawQuery("""
            SELECT e.session_id FROM harness_event e JOIN harness_session s ON s.id = e.session_id
            WHERE e.position > CAST(? AS INTEGER) AND e.position <= CAST(? AS INTEGER) AND s.closed_at IS NOT NULL
            ORDER BY e.position LIMIT 1
        """.trimIndent(), range).use { if (it.moveToFirst()) it.getString(0) else null }
            ?: return@locked null
        val bounds = arrayOf(session, *range)
        val last = db.rawQuery("""
            SELECT MAX(position) FROM harness_event WHERE session_id = ?
            AND position > CAST(? AS INTEGER) AND position <= CAST(? AS INTEGER)
        """.trimIndent(), bounds).use { it.moveToFirst(); it.getLong(0) }
        val lines = ArrayDeque<String>()
        db.rawQuery("""
            SELECT json_extract(payload, '$.role'), json_extract(payload, '$.content') FROM harness_event
            WHERE session_id = ? AND position > CAST(? AS INTEGER) AND position <= CAST(? AS INTEGER)
              AND json_extract(payload, '$.role') IN ('user', 'assistant')
              AND trim(json_extract(payload, '$.content')) <> ''
            ORDER BY position DESC LIMIT 40
        """.trimIndent(), bounds).use { cursor ->
            var chars = 0
            while (cursor.moveToNext()) {
                val user = cursor.getString(0) == "user"
                val text = cursor.getString(1).trim()
                if (text.isEmpty()) continue
                val limit = if (user) 2_000 else 500
                val line = (if (user) "USER: " else "ASSISTANT: ") +
                    if (text.length > limit) text.take(limit) + "…" else text
                if (chars + line.length > 24_000) break
                lines.addFirst(line)
                chars += line.length + 1
            }
        }
        val externalContext = db.rawQuery("""
            SELECT c.name FROM harness_call c JOIN harness_run r ON r.id = c.run_id WHERE r.session_id = ?
        """.trimIndent(), arrayOf(session)).use { cursor ->
            val external = Regex("^(?:web[_-]?|deepseek[_-]?search|search|fetch|browse|http|curl|wget)", RegexOption.IGNORE_CASE)
            generateSequence { if (cursor.moveToNext()) cursor.getString(0) else null }
                .any { external.containsMatchIn(it) || it.startsWith("mcp_") }
        }
        Batch(last, lines.joinToString("\n\n"), externalContext)
    }
}
