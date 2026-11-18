package com.locusable.admh.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.data.migration.DataMigration
import com.locusable.admh.domain.card.CardRecord
import java.io.File
import java.util.Locale

internal data class IndexedContent(val id: String, val sourceId: String, val text: String, val category: String,
    val createdAt: Long, val fingerprint: String, val vectorReady: Boolean, val archived: Boolean)

internal data class IndexProgress(val complete: Boolean, val ready: Int, val total: Int)

internal object ContentIndex {
    private const val VERSION = "keywords-v3:${ContentVectors.VERSION}"
    private val word = Regex("[\\p{L}\\p{N}]+")

    fun terms(text: String): Set<String> = buildSet {
        word.findAll(text.lowercase(Locale.ROOT)).forEach { match ->
            add(match.value)
            if (match.value.any { it in '\u4e00'..'\u9fff' }) {
                addAll(match.value.windowed(2))
                match.value.filter { it in '\u4e00'..'\u9fff' }.forEach { add(it.toString()) }
            }
        }
    }

    fun refresh(context: Context, readCards: (String) -> List<CardRecord>): IndexProgress {
        val db = RecordingDatabase.get(context).writableDatabase
        val version = "$VERSION:${DataMigration.version(context)}"
        val result = db.inTransaction {
            val previous = rawQuery("SELECT version, complete FROM index_version WHERE id = 1", null).use {
                if (it.moveToFirst()) it.getString(0) to (it.getInt(1) != 0) else null
            }
            val rebuild = previous?.first != version
            val sources = rawQuery(if (rebuild) "SELECT id FROM recording" else "SELECT source_id FROM index_dirty", null)
                .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
            if (rebuild) {
                if (sources.isNotEmpty()) DataMigration.preparing(context, 0, sources.size)
                delete("indexed_card", null, null)
            }
            sources.forEachIndexed { index, source ->
                if (!rebuild) delete("indexed_card", "source_id = ?", arrayOf(source))
                readCards(source).filter { it.intakeComplete }.forEach { record ->
                    val text = ContentVectors.source(record)
                    val fingerprint = ContentVectors.fingerprint(record)
                    val vector = File(AppStorage.directory(context, "recordings/cards"), "${record.id}.vector")
                    insertOrThrow("indexed_card", null, ContentValues().apply {
                        put("id", record.id); put("source_id", source); put("text", text); put("category", record.category)
                        put("created_at", record.createdAt); put("fingerprint", fingerprint)
                        put("vector_ready", if (ContentVectors.read(vector, fingerprint) != null) 1 else 0)
                        put("archived", if (record.archived) 1 else 0)
                    })
                    terms(text).forEach { term ->
                        execSQL("INSERT INTO indexed_term(card_id, term) VALUES (?, ?)", arrayOf(record.id, term))
                    }
                }
                if (rebuild) DataMigration.preparing(context, index + 1, sources.size)
            }
            if (sources.isNotEmpty()) delete("index_dirty", null, null)
            val counts = rawQuery("SELECT count(*), coalesce(sum(vector_ready), 0) FROM indexed_card", null).use {
                check(it.moveToFirst())
                it.getInt(1) to it.getInt(0)
            }
            val complete = (!rebuild && previous?.second == true) || counts.first == counts.second
            if (rebuild || previous?.second != complete) {
                execSQL("INSERT OR REPLACE INTO index_version(id, version, complete) VALUES (1, ?, ?)",
                    arrayOf(version, if (complete) 1 else 0))
            }
            IndexProgress(complete, counts.first, counts.second)
        }
        DataMigration.publish(context, result)
        return result
    }

    fun keywordResults(context: Context, query: String, excludeId: String, after: Long = 0, before: Long = Long.MAX_VALUE): List<IndexedContent> {
        val tokens = terms(query.take(300)).toList()
        if (tokens.isEmpty()) return emptyList()
        val placeholders = tokens.joinToString(",") { "?" }
        return documents(context, """
            SELECT c.* FROM indexed_term t JOIN indexed_card c ON t.card_id = c.id
            WHERE t.term IN ($placeholders) AND c.archived = 0 AND c.id <> ? AND c.source_id <> ?
            AND c.created_at >= ? AND c.created_at < ?
            GROUP BY c.id ORDER BY count(*) DESC, c.id DESC LIMIT 20
        """.trimIndent(), (tokens + listOf(excludeId, excludeId, after.toString(), before.toString())).toTypedArray())
    }

    fun vectorDocuments(context: Context, excludeId: String, after: Long = 0, before: Long = Long.MAX_VALUE): List<IndexedContent> = documents(context,
        "SELECT * FROM indexed_card WHERE vector_ready = 1 AND archived = 0 AND id <> ? AND source_id <> ? AND created_at >= ? AND created_at < ?",
        arrayOf(excludeId, excludeId, after.toString(), before.toString()))

    fun pending(context: Context): List<Pair<String, String>> = RecordingDatabase.get(context).readableDatabase
        .rawQuery("SELECT id, fingerprint FROM indexed_card WHERE vector_ready = 0 ORDER BY id", null).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1)) }
        }

    private fun documents(context: Context, sql: String, args: Array<String>): List<IndexedContent> =
        RecordingDatabase.get(context).readableDatabase.rawQuery(sql, args).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.document()) }
        }

    private fun Cursor.document() = IndexedContent(
        getString(getColumnIndexOrThrow("id")), getString(getColumnIndexOrThrow("source_id")),
        getString(getColumnIndexOrThrow("text")), getString(getColumnIndexOrThrow("category")),
        getLong(getColumnIndexOrThrow("created_at")), getString(getColumnIndexOrThrow("fingerprint")),
        getInt(getColumnIndexOrThrow("vector_ready")) != 0, getInt(getColumnIndexOrThrow("archived")) != 0,
    )
}
