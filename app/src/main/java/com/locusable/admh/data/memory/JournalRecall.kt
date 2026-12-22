package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import java.nio.ByteBuffer

/** Local retrieval supplies evidence. Only the extraction result decides membership and links. */
internal object JournalRecall {
    private const val WINDOWS = 6
    private const val RECENT = 12
    private const val NEAREST = 12

    private fun decode(bytes: ByteArray): FloatArray? {
        if (bytes.size != 384 * Float.SIZE_BYTES) return null
        val data = ByteBuffer.wrap(bytes)
        return FloatArray(384) { data.float }.takeIf { it.all(Float::isFinite) && it.any { value -> value != 0f } }
    }

    fun indexedBlocks(db: SQLiteDatabase, ids: Collection<String>): Map<String,FloatArray> = buildMap {
        for (batch in ids.chunked(500)) {
            val marks = batch.joinToString(",") { "?" }
            db.rawQuery("SELECT owner,embedding FROM journal_vector WHERE type='block' AND version=? AND owner IN ($marks)",
                (listOf(JournalVectors.VERSION) + batch).toTypedArray()).use { c ->
                while (c.moveToNext()) decode(c.getBlob(1))?.let { put(c.getString(0),it) }
            }
        }
    }

    // Keep separate query vectors for successive parts of a conversation. A long last topic
    // should not drown out a short follow-up at the beginning of the batch.
    suspend fun queries(context: Context, rows: List<MemorySegment>): List<FloatArray> {
        if (rows.isEmpty() || !MemoryVectors.enabled(context)) return emptyList()
        val cached = SessionStore.read(context) { db ->
            val marks = rows.joinToString(",") { "?" }
            db.rawQuery("SELECT memory_id,embedding FROM memory_vector WHERE version=? AND memory_id IN ($marks)",
                (listOf(MemoryVectors.VERSION) + rows.map { it.id }).toTypedArray()).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) decode(cursor.getBlob(1))?.let { put(cursor.getString(0),it) }
                }
            }
        }
        return rows.chunked((rows.size + WINDOWS - 1) / WINDOWS).mapNotNull { window ->
            val available = window.mapNotNull { cached[it.id] }
            if (available.size < window.size) {
                JournalVectors.embed(context,window.joinToString("\n") { it.text })?.let { return@mapNotNull it }
            }
            if (available.isEmpty()) null else FloatArray(384) { i -> available.sumOf { it[i].toDouble() }.toFloat() }
        }
    }

    private class Ranking {
        val scores = mutableMapOf<String,Double>()
        private var floor = 0.0

        fun offer(id: String, score: Double) {
            if (score <= floor || score <= (scores[id] ?: 0.0)) return
            scores[id] = score
            if (scores.size > NEAREST) {
                val last = scores.minBy { it.value }
                scores.remove(last.key)
                floor = last.value
            }
        }
    }

    private fun nearest(rankings: List<Ranking>): List<String> {
        val ranked = rankings.map { it.scores.entries.sortedByDescending { pair -> pair.value } }
        val nearest = linkedSetOf<String>()
        for (i in 0 until NEAREST) for (list in ranked) {
            if (nearest.size < NEAREST) list.getOrNull(i)?.let { nearest.add(it.key) }
        }
        return nearest.toList()
    }

    fun pages(db: SQLiteDatabase, queries: List<FloatArray>): List<String> {
        if (queries.isEmpty()) return emptyList()
        val rankings = queries.map { Ranking() }
        JournalVectors.indexedPages(db) { id,bytes ->
            val vector = decode(bytes) ?: return@indexedPages
            for (i in queries.indices) rankings[i].offer(id,ContentIndex.cosine(queries[i],vector))
        }
        return nearest(rankings)
    }

    fun candidates(db: SQLiteDatabase, start: Long, firstAt: Long, queries: List<FloatArray>): List<String> {
        val recent = linkedSetOf<String>()
        // A newly extended event may have an old start time and no rebuilt vector yet.
        db.rawQuery("""SELECT coalesce(b.parent_id,b.record_key) FROM block_source s
            JOIN block b ON b.record_key=s.block_id WHERE b.occurred_at BETWEEN ? AND ?
            ORDER BY s.ID DESC LIMIT 12""",arrayOf(start.toString(),firstAt.toString())).use { c ->
            while (c.moveToNext()) recent.add(c.getString(0))
        }
        val fallback = linkedSetOf<String>()
        val rankings = queries.map { Ranking() }
        val join = if (queries.isEmpty()) "" else
            "LEFT JOIN journal_vector v ON v.type='block' AND v.owner=b.record_key AND v.version=?"
        val args = if (queries.isEmpty()) arrayOf(firstAt.toString()) else arrayOf(JournalVectors.VERSION,firstAt.toString())
        val embedding = if (queries.isEmpty()) "NULL" else "v.embedding"
        db.rawQuery("""SELECT coalesce(b.parent_id,b.record_key),b.occurred_at,$embedding
            FROM block b $join WHERE b.occurred_at<=?
            AND EXISTS(SELECT 1 FROM block_source s WHERE s.block_id=b.record_key)
            ORDER BY b.occurred_at DESC,b.record_key DESC""",args).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                if (c.getLong(1) >= start && recent.size < RECENT) recent.add(id)
                if (c.getLong(1) < start && fallback.size < 3) fallback.add(id)
                if (queries.isEmpty() && fallback.size == 3) break
                if (id in recent || c.isNull(2)) continue
                val vector = decode(c.getBlob(2)) ?: continue
                for (i in queries.indices) rankings[i].offer(id,ContentIndex.cosine(queries[i],vector))
            }
        }
        val ordered = linkedSetOf<String>()
        val current = recent.toList()
        val semantic = nearest(rankings)
        for (i in 0 until maxOf(current.size,semantic.size)) {
            current.getOrNull(i)?.let(ordered::add)
            semantic.getOrNull(i)?.let(ordered::add)
        }
        return (ordered + fallback).toList()
    }
}
