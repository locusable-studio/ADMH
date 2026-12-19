package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.work.*
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.symbols.*
import com.locusable.admh.speaker.SpeakerStore
import com.locusable.admh.speaker.SpeakerModelStore
import java.nio.ByteBuffer
import kotlinx.coroutines.*

internal fun SQLiteDatabase.createMemoryVectors() {
    execSQL("CREATE TABLE memory_vector (memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE, version TEXT NOT NULL, embedding BLOB NOT NULL)")
    execSQL("CREATE INDEX memory_vector_version ON memory_vector(version, memory_id)")
}

internal object MemoryVectors {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private const val VERSION = "memory-v1:" + EmbeddingModelStore.VERSION
    fun enabled(context: Context) = com.locusable.admh.data.settings.memoryDisplayPreferences(context)
        .getBoolean("semantic-search",true)

    suspend fun progress(context: Context) = SessionStore.readSnapshot(context) { db ->
        db.rawQuery("""SELECT (SELECT count(*) FROM memory_vector v JOIN ambient_memory m ON m.id=v.memory_id
            WHERE v.version=? AND m.low_info=0), (SELECT count(*) FROM ambient_memory WHERE low_info=0)""",
            arrayOf(VERSION)).use {
                it.moveToFirst()
                val (indexed, total) = JournalVectors.progress(db)
                it.getInt(0) + indexed to it.getInt(1) + total
            }
    }

    suspend fun rebuild(context: Context) {
        SessionStore.locked(context) {
            it.delete("memory_vector",null,null)
            it.delete("journal_vector",null,null)
        }
        changes.value++
        com.locusable.admh.capture.MemoryVectorWorker.enqueue(context,ExistingWorkPolicy.REPLACE)
    }

    suspend fun pending(context: Context): List<MemorySegment> = SessionStore.locked(context) { db ->
        db.rawQuery("SELECT m.id FROM ambient_memory m LEFT JOIN memory_vector v ON v.memory_id=m.id AND v.version=? WHERE v.memory_id IS NULL AND m.low_info=0 ORDER BY m.started_at, m.id LIMIT 32", arrayOf(VERSION)).use { cursor ->
            buildList { while (cursor.moveToNext()) MemoryStore.read(db, cursor.getString(0))?.let(::add) }
        }
    }
    suspend fun save(context: Context, memory: MemorySegment, vector: FloatArray) {
        require(vector.size == 384 && vector.all { it.isFinite() } && vector.any { it != 0f })
        val bytes = ByteBuffer.allocate(vector.size * 4).apply { vector.forEach { putFloat(it) } }.array()
        SessionStore.locked(context) { db ->
            if (MemoryStore.read(db, memory.id)?.text == memory.text)
                db.execSQL("INSERT OR REPLACE INTO memory_vector(memory_id,version,embedding) VALUES(?,?,?)", arrayOf(memory.id, VERSION, bytes))
            changes.value++
        }
    }
    suspend fun search(context: Context, query: String, after: Long = 0, before: Long = Long.MAX_VALUE,
        offset: Int = 0, limit: Int = 20, speaker: String = "", endedBy: Long = Long.MAX_VALUE,
        embed: suspend (String) -> FloatArray? = { SymbolMatcher.embedContent(context, it) }): List<MemorySegment> = withContext(Dispatchers.IO) {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..101)
        val vector = if (query.isBlank() || !enabled(context)) null else try { embed(query) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
            catch (_: LinkageError) { null }
        SessionStore.locked(context) { db ->
            if (query.isBlank()) return@locked MemoryStore.search(db, "", after, before, offset, limit, speaker, endedBy)
            val names = JournalStore.searchNames(db,query.trim())
            val terms = names.flatMapTo(mutableSetOf(),ContentIndex::terms)
            val lexical = mutableListOf<Pair<MemorySegment, Int>>()
            val semantic = mutableListOf<Pair<MemorySegment, Double>>()
            db.rawQuery("SELECT m.id,m.session_id,m.started_at,m.ended_at,m.text,v.embedding,m.speaker_id,m.speaker_status,m.speaker_score,p.name,p.is_self,m.audio_tags,m.speaker_self_coverage FROM ambient_memory m LEFT JOIN speaker_profile p ON p.id=m.speaker_id AND p.id='${SpeakerStore.SELF_ID}' AND p.model_version='${SpeakerModelStore.VERSION}' LEFT JOIN memory_vector v ON v.memory_id=m.id AND v.version=? WHERE m.started_at>=? AND m.started_at<? AND m.ended_at<=? AND m.low_info=0 AND (?='' OR (p.is_self=1 AND m.speaker_status='matched' AND (?='self' OR p.id=? OR p.name=?))) ORDER BY m.started_at DESC,m.id DESC",
                arrayOf(VERSION, after.toString(), before.toString(), endedBy.toString(), speaker, speaker, speaker, speaker)).use { cursor ->
                while (cursor.moveToNext()) {
                    val status = cursor.getString(7).let { if(it == "matched" && cursor.isNull(9)) "unidentified" else it }
                    val row = MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4),
                        com.locusable.admh.speaker.SpeakerMatch(cursor.getString(6),status,cursor.getFloat(8), selfCoverage = if (cursor.isNull(12)) null else cursor.getFloat(12)),cursor.getString(9),cursor.getInt(10)==1,
                        audioTags = cursor.getString(11)?.let { com.locusable.admh.domain.memory.AudioTags.fromJson(org.json.JSONObject(it)) })
                    val hits = terms.count { row.text.contains(it, ignoreCase = true) }
                    val exact = names.any { row.text.contains(it, ignoreCase = true) }
                    if (exact || hits > 0) lexical.add(row to (hits + if (exact) 1000 else 0))
                    if (vector != null && !cursor.isNull(5)) {
                        val bytes = cursor.getBlob(5)
                        if (bytes.size == vector.size * 4) {
                            val buffer = ByteBuffer.wrap(bytes)
                            val score = ContentIndex.cosine(vector, FloatArray(vector.size) { buffer.float })
                            if (score > 0) semantic.add(row to score)
                        }
                    }
                }
            }
            val scores = linkedMapOf<String, Double>()
            val rows = mutableMapOf<String, MemorySegment>()
            listOf(lexical.sortedByDescending { it.second }.map { it.first }, semantic.sortedByDescending { it.second }.map { it.first }).forEach { ranking ->
                ranking.forEachIndexed { index, row ->
                    rows[row.id] = row
                    scores[row.id] = (scores[row.id] ?: 0.0) + 1.0 / (61 + index)
                }
            }
            scores.entries.sortedByDescending { it.value }.drop(offset).take(limit).map { rows.getValue(it.key) }
        }
    }
}
