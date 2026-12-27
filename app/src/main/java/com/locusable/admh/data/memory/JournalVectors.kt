package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.speaker.SpeakerStore
import com.locusable.admh.symbols.EmbeddingModelStore
import com.locusable.admh.symbols.SymbolMatcher
import kotlinx.coroutines.CancellationException
import java.nio.ByteBuffer

internal val selfSourceFilter = """EXISTS (SELECT 1 FROM block_source s JOIN ambient_memory m ON m.record_key=s.memory_id
    JOIN speaker_profile p ON p.record_key=m.speaker_id WHERE s.block_id=b.record_key AND m.speaker_status='matched'
    AND p.record_key='${SpeakerStore.SELF_ID}' AND p.model_version='${SpeakerModelStore.VERSION}' AND p.is_self=1)"""

internal fun SQLiteDatabase.createJournalAssistant() {
    execSQL("""CREATE TABLE journal_change(id INTEGER PRIMARY KEY AUTOINCREMENT, created_at INTEGER NOT NULL,
        label TEXT NOT NULL, scope TEXT NOT NULL, previous TEXT NOT NULL, applied TEXT NOT NULL,
        dangerous INTEGER NOT NULL, undone_at INTEGER)""")
    execSQL("""CREATE TABLE journal_vector(type TEXT NOT NULL, owner TEXT NOT NULL, version TEXT NOT NULL,
        embedding BLOB NOT NULL, PRIMARY KEY(type,owner)) WITHOUT ROWID""")
    createJournalVectorTriggers("id")
}

internal fun SQLiteDatabase.createJournalVectorTriggers(key: String) {
    createVectorTriggers("block","title,body",key)
    createVectorTriggers("page","name,description",key)
    for ((operation, ids) in listOf("insert" to "NEW.page_id", "delete" to "OLD.page_id", "update" to "OLD.page_id,NEW.page_id")) {
        execSQL("""CREATE TRIGGER alias_vector_$operation AFTER $operation ON page_alias BEGIN
            DELETE FROM journal_vector WHERE type='page' AND owner IN ($ids); END""")
    }
}

internal fun SQLiteDatabase.createBlockVectorTriggers() = createVectorTriggers("block","title,body")

private fun SQLiteDatabase.createVectorTriggers(table: String, fields: String, key: String = "id") {
    execSQL("""CREATE TRIGGER ${table}_vector_update AFTER UPDATE OF $fields ON $table BEGIN
        DELETE FROM journal_vector WHERE type='$table' AND owner=OLD.$key; END""")
    execSQL("""CREATE TRIGGER ${table}_vector_delete AFTER DELETE ON $table BEGIN
        DELETE FROM journal_vector WHERE type='$table' AND owner=OLD.$key; END""")
}

internal data class JournalDocument(val type: String, val id: String, val text: String)

internal object JournalVectors {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    const val VERSION = "journal-v2:" + EmbeddingModelStore.VERSION
    private const val blockText = """trim(b.title||' '||b.body||' '||coalesce(
        (SELECT group_concat(f.content,' ') FROM journal_fact f
         WHERE f.block_id=b.record_key AND instr(b.body,f.content)=0),''))"""
    private const val pageText = """trim(b.name||' '||b.description||' '||coalesce(
        (SELECT group_concat(name,' ') FROM page_alias WHERE page_id=b.record_key),''))"""
    private const val linked = "EXISTS (SELECT 1 FROM block_page l WHERE l.page_id=b.record_key AND l.origin!='excluded')"

    private fun documents(type: String, fields: String): String {
        require(type == "page" || type == "block")
        val filter = if (type == "page") linked else "1"
        return """SELECT $fields FROM $type b LEFT JOIN journal_vector v
            ON v.type='$type' AND v.owner=b.record_key AND v.version=? WHERE $filter"""
    }

    fun indexedPages(db: SQLiteDatabase, visit: (String,ByteArray) -> Unit) {
        val sql = documents("page","b.record_key,v.embedding") + " AND v.embedding IS NOT NULL ORDER BY b.record_key"
        db.rawQuery(sql,arrayOf(VERSION)).use { rows ->
            while (rows.moveToNext()) visit(rows.getString(0),rows.getBlob(1))
        }
    }

    fun progress(db: SQLiteDatabase): Pair<Int,Int> {
        var indexed = 0
        var total = 0
        for (type in listOf("page","block")) {
            db.rawQuery(documents(type,"count(v.owner),count(*)"), arrayOf(VERSION)).use {
                it.moveToFirst()
                indexed += it.getInt(0)
                total += it.getInt(1)
            }
        }
        return indexed to total
    }

    suspend fun pending(context: Context) = SessionStore.readSnapshot(context) { db ->
        buildList {
            for ((type, text) in listOf("page" to pageText, "block" to blockText)) {
                val sql = documents(type, "b.record_key,$text") + " AND v.owner IS NULL LIMIT 16"
                db.rawQuery(sql,arrayOf(VERSION)).use { rows ->
                    while (rows.moveToNext()) add(JournalDocument(type, rows.getString(0), rows.getString(1)))
                }
            }
        }
    }

    suspend fun save(context: Context, doc: JournalDocument, vector: FloatArray) {
        require(vector.size == 384 && vector.all { it.isFinite() } && vector.any { it != 0f })
        val bytes = ByteBuffer.allocate(vector.size * 4).apply { vector.forEach { putFloat(it) } }.array()
        SessionStore.locked(context) { db ->
            val text = if (doc.type == "page") pageText else blockText
            val sql = documents(doc.type, "?,b.record_key,?,?") + " AND b.record_key=? AND $text=?"
            db.execSQL("""INSERT INTO journal_vector(type,owner,version,embedding) $sql
                ON CONFLICT(type,owner) DO UPDATE SET version=excluded.version,embedding=excluded.embedding""",
                arrayOf(doc.type, VERSION, bytes, VERSION, doc.id, doc.text))
            MemoryVectors.changes.value++
        }
    }

    suspend fun embed(context: Context, query: String): FloatArray? {
        if (!MemoryVectors.enabled(context)) return null
        return try { SymbolMatcher.embedContent(context, query) }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { null }
        catch (_: LinkageError) { null }
    }

    fun rank(db: SQLiteDatabase, pages: Boolean, query: String, vector: FloatArray?, range: Pair<Long,Long>,
        page: String? = null, kind: String? = null, roots: Boolean = false, selfOnly: Boolean = false, done: Boolean? = null): List<String> {
        val args = mutableListOf(VERSION)
        val sql = if (pages) documents("page","b.record_key,$pageText,v.embedding") + " ORDER BY b.updated_at DESC,b.record_key"
        else buildString {
            append(documents("block","b.record_key,$blockText,v.embedding"))
            append(" AND b.occurred_at>=? AND b.occurred_at<?")
            args.add(range.first.toString())
            args.add(range.second.toString())
            if (page != null) {
                append(" AND EXISTS (SELECT 1 FROM block_page l WHERE l.block_id=b.record_key AND l.page_id=? AND l.origin!='excluded')")
                args.add(page)
            }
            if (kind != null) { append(" AND b.kind=?"); args.add(kind) }
            if (done != null) { append(" AND b.kind='todo' AND b.done=?"); args.add(if (done) "1" else "0") }
            if (roots) append(" AND b.parent_id IS NULL")
            if (selfOnly) append(" AND $selfSourceFilter")
            append(" ORDER BY b.occurred_at DESC,b.rowid DESC")
        }
        val match = ContentIndex.RecallQuery(listOf(query))
        val lexical = mutableListOf<Pair<String,Int>>()
        val semantic = mutableListOf<Pair<String,Double>>()
        db.rawQuery(sql, args.toTypedArray()).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                val text = rows.getString(1)
                val hits = match.score(text)
                if (hits > 0) lexical.add(id to hits)
                if (vector == null || rows.isNull(2)) continue
                val bytes = rows.getBlob(2)
                if (bytes.size != vector.size * 4) continue
                val buffer = ByteBuffer.wrap(bytes)
                val score = ContentIndex.cosine(vector, FloatArray(vector.size) { buffer.float })
                if (score > 0) semantic.add(id to score)
            }
        }
        return rankMatches(lexical,semantic)
    }

    fun rankMatches(lexical: List<Pair<String,Int>>, semantic: List<Pair<String,Double>>): List<String> {
        val exact = lexical.filter { it.second == Int.MAX_VALUE }.mapTo(hashSetOf()) { it.first }
        val ranked = fuse(lexical.sortedByDescending { it.second }.map { it.first },
            semantic.sortedByDescending { it.second }.map { it.first })
        return if (exact.isEmpty()) ranked else ranked.sortedByDescending { it in exact }
    }

    internal fun fuse(lexical: List<String>, semantic: List<String>): List<String> {
        val scores = linkedMapOf<String, Double>()
        for (ranking in listOf(lexical, semantic)) ranking.forEachIndexed { index, id ->
            scores[id] = (scores[id] ?: 0.0) + 1.0 / (61 + index)
        }
        return scores.keys.sortedByDescending { scores.getValue(it) }
    }
}
