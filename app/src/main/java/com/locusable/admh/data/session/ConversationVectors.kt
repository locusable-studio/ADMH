package com.locusable.admh.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.symbols.SymbolMatcher
import java.nio.ByteBuffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal fun SQLiteDatabase.createConversationVectors() {
    execSQL("CREATE TABLE conversation_vector (event_position INTEGER PRIMARY KEY NOT NULL REFERENCES harness_event(position) ON DELETE CASCADE, version TEXT NOT NULL, embedding BLOB NOT NULL)")
    execSQL("CREATE INDEX conversation_vector_version ON conversation_vector(version,event_position)")
}

internal data class ConversationVectorSource(val position: Long, val text: String)

internal object ConversationVectors {
    const val VERSION = "conversation-v1:" + EmbeddingModelStore.VERSION
    val changes = MutableStateFlow(0L)
    internal const val VISIBLE = """(json_extract(e.payload,'$.role')='user' OR
        (json_extract(e.payload,'$.role')='assistant' AND json_type(e.payload,'$.responseItems') IS NULL))
        AND length(trim(COALESCE(json_extract(e.payload,'$.content'),'')))>0"""

    suspend fun pending(context: Context): List<ConversationVectorSource> = SessionStore.locked(context) { db ->
        db.rawQuery("""SELECT e.position,json_extract(e.payload,'$.content') FROM harness_event e
            LEFT JOIN conversation_vector v ON v.event_position=e.position AND v.version=?
            WHERE v.event_position IS NULL AND $VISIBLE ORDER BY e.position LIMIT 16""",
            arrayOf(VERSION)).use { cursor ->
            buildList { while (cursor.moveToNext()) add(ConversationVectorSource(cursor.getLong(0), cursor.getString(1))) }
        }
    }

    suspend fun save(context: Context, source: ConversationVectorSource, vector: FloatArray) {
        require(vector.size == ContentVectors.DIMENSIONS && vector.all { it.isFinite() } && vector.any { it != 0f })
        val bytes = ByteBuffer.allocate(vector.size * 4).apply { vector.forEach { putFloat(it) } }.array()
        SessionStore.locked(context) { db ->
            db.execSQL("""INSERT OR REPLACE INTO conversation_vector(event_position,version,embedding)
                SELECT e.position,?,? FROM harness_event e WHERE e.position=? AND $VISIBLE
                AND json_extract(e.payload,'$.content')=?""", arrayOf(VERSION, bytes, source.position, source.text))
        }
    }

    suspend fun embedQuery(context: Context, args: JSONObject): FloatArray? {
        val query = args.optString("query")
        require(query.length <= 300)
        if (args.optLong("event_position") > 0 || query.isBlank()) return null
        return try { SymbolMatcher.embedContent(context, query) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        catch (_: LinkageError) { null }
    }
}
