package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.symbols.EmbeddingModelStore
import java.nio.ByteBuffer

internal object TopicVectors {
    const val VERSION = "topic-v1:" + EmbeddingModelStore.VERSION
    private const val TEXT = """coalesce(nullif(trim(coalesce(nullif(t.title,''),t.provisional_title) || char(10) || t.summary, char(10) || ' '),''),
        (SELECT substr(m.text,1,2000) FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
         WHERE s.topic_id=t.id ORDER BY m.started_at,m.id LIMIT 1),'')"""
    private const val CURRENT = "v.topic_id=t.id AND v.version=? AND v.source=$TEXT"

    data class Source(val id: String, val text: String)

    fun createTable(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE topic_vector (
            topic_id TEXT PRIMARY KEY NOT NULL REFERENCES memory_topic(id) ON DELETE CASCADE,
            version TEXT NOT NULL, source TEXT NOT NULL, embedding BLOB NOT NULL)""")
    }

    suspend fun pending(context: Context) = SessionStore.locked(context) { db ->
        db.rawQuery("""SELECT t.id,$TEXT FROM memory_topic t LEFT JOIN topic_vector v ON $CURRENT
            WHERE v.topic_id IS NULL AND $TEXT<>'' ORDER BY t.started_at,t.id LIMIT 16""", arrayOf(VERSION)).use { c ->
            buildList { while (c.moveToNext()) add(Source(c.getString(0), c.getString(1))) }
        }
    }

    suspend fun save(context: Context, source: Source, vector: FloatArray) {
        require(vector.size == ContentVectors.DIMENSIONS && vector.all { it.isFinite() } && vector.any { it != 0f })
        val bytes = ByteBuffer.allocate(vector.size * 4).apply { vector.forEach { putFloat(it) } }.array()
        SessionStore.locked(context) { db ->
            db.execSQL("""INSERT OR REPLACE INTO topic_vector(topic_id,version,source,embedding)
                SELECT t.id,?,?,? FROM memory_topic t WHERE t.id=? AND $TEXT=?""",
                arrayOf(VERSION, source.text, bytes, source.id, source.text))
        }
    }

    fun hasCandidates(db: SQLiteDatabase, after: Long, before: Long): Boolean = db.rawQuery("""
        SELECT 1 FROM memory_topic t JOIN topic_vector v ON $CURRENT
        WHERE t.started_at<? AND t.ended_at>=? LIMIT 1
    """.trimIndent(), arrayOf(VERSION, before.toString(), after.toString())).use { it.moveToFirst() }

    fun ranked(db: SQLiteDatabase, vector: FloatArray, after: Long, before: Long): List<String> =
        db.rawQuery("""SELECT t.id,v.embedding FROM memory_topic t JOIN topic_vector v ON $CURRENT
            WHERE t.started_at<? AND t.ended_at>=? ORDER BY t.started_at DESC,t.id DESC""",
            arrayOf(VERSION, before.toString(), after.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val bytes = c.getBlob(1)
                    if (bytes.size != vector.size * 4) continue
                    val buffer = ByteBuffer.wrap(bytes)
                    val score = CardMemoryRepository.cosine(vector, FloatArray(vector.size) { buffer.float })
                    if (score > 0) add(c.getString(0) to score)
                }
            }.sortedByDescending { it.second }.map { it.first }
        }
}
