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
    const val MAX_LENGTH = 12_000

    data class Snapshot(val text: String, val through: Long)
    data class Batch(val through: Long, val transcript: String, val externalContext: Boolean)

    private fun preferences(context: Context) = StoragePreferences.get(context, "chat-long-term-memory")
    private fun snapshot(preferences: SharedPreferences) = Snapshot(
        preferences.getString("text", "").orEmpty(), preferences.getLong("through", 0),
    )

    fun read(context: Context): Snapshot = preferences(context).let { synchronized(it) { snapshot(it) } }

    fun observe(context: Context) = callbackFlow {
        val preferences = preferences(context)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(read(context).text) }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        trySend(read(context).text)
        awaitClose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun save(context: Context, text: String) {
        require(text.length <= MAX_LENGTH)
        SessionStore.locked(context) { db ->
            val preferences = preferences(context)
            synchronized(preferences) {
                // A manual edit supersedes every message that was already in the log.
                preferences.edit().putString("text", text)
                    .putLong("through", maxOf(snapshot(preferences).through, latestPosition(db))).apply()
            }
        }
    }

    fun append(context: Context, base: Snapshot, through: Long, candidates: List<String>): Boolean {
        require(through > base.through)
        val preferences = preferences(context)
        return synchronized(preferences) {
            if (snapshot(preferences) != base) return@synchronized false
            val text = StringBuilder(base.text)
            val entries = base.text.lineSequence().map { it.trim().removePrefix("- ").trim() }.toMutableSet()
            for (candidate in candidates) {
                val entry = candidate.trim().lines().joinToString("\n  ")
                if (entry.isBlank() || !entries.add(entry) || "\n- $entry\n" in "\n${base.text}\n") continue
                val separator = if (text.isEmpty() || text.endsWith("\n")) "" else "\n"
                if (text.length + separator.length + 2 + entry.length <= MAX_LENGTH)
                    text.append(separator).append("- ").append(entry)
            }
            preferences.edit().putString("text", text.toString()).putLong("through", through).apply()
            true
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
