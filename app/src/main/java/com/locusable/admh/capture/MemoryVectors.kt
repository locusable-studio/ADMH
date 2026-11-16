package com.locusable.admh.capture

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.work.*
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.symbols.*
import java.nio.ByteBuffer
import kotlinx.coroutines.*

internal fun SQLiteDatabase.createMemoryVectors() {
    execSQL("CREATE TABLE memory_vector (memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE, version TEXT NOT NULL, embedding BLOB NOT NULL)")
    execSQL("CREATE INDEX memory_vector_version ON memory_vector(version, memory_id)")
}

internal object MemoryVectors {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private const val VERSION = "memory-v1:" + EmbeddingModelStore.VERSION
    suspend fun pending(context: Context): List<MemorySegment> = HarnessStore.locked(context) { db ->
        db.rawQuery("SELECT m.id FROM ambient_memory m LEFT JOIN memory_vector v ON v.memory_id=m.id AND v.version=? WHERE v.memory_id IS NULL ORDER BY m.started_at, m.id LIMIT 32", arrayOf(VERSION)).use { cursor ->
            buildList { while (cursor.moveToNext()) MemoryStore.read(db, cursor.getString(0))?.let(::add) }
        }
    }
    suspend fun save(context: Context, memory: MemorySegment, vector: FloatArray) {
        require(vector.size == ContentVectors.DIMENSIONS && vector.all { it.isFinite() } && vector.any { it != 0f })
        val bytes = ByteBuffer.allocate(vector.size * 4).apply { vector.forEach { putFloat(it) } }.array()
        HarnessStore.locked(context) { db ->
            if (MemoryStore.read(db, memory.id)?.text == memory.text)
                db.execSQL("INSERT OR REPLACE INTO memory_vector(memory_id,version,embedding) VALUES(?,?,?)", arrayOf(memory.id, VERSION, bytes))
            changes.value++
        }
    }
    suspend fun search(context: Context, query: String, after: Long = 0, before: Long = Long.MAX_VALUE,
        offset: Int = 0, limit: Int = 20, speaker: String = "",
        embed: suspend (String) -> FloatArray? = { SymbolMatcher.embedContent(context, it) }): List<MemorySegment> = withContext(Dispatchers.IO) {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..51)
        val vector = if (query.isBlank()) null else try { embed(query) }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { null }
            catch (_: LinkageError) { null }
        HarnessStore.locked(context) { db ->
            if (query.isBlank()) return@locked MemoryStore.search(db, "", after, before, offset, limit, speaker)
            val terms = CardMemoryRepository.terms(query)
            val lexical = mutableListOf<Pair<MemorySegment, Int>>()
            val semantic = mutableListOf<Pair<MemorySegment, Double>>()
            db.rawQuery("SELECT m.id,m.session_id,m.started_at,m.ended_at,m.text,v.embedding,m.speaker_id,m.speaker_status,m.speaker_score,p.name,p.is_self FROM ambient_memory m LEFT JOIN speaker_profile p ON p.id=m.speaker_id LEFT JOIN memory_vector v ON v.memory_id=m.id AND v.version=? WHERE m.started_at>=? AND m.started_at<? AND (?='' OR m.speaker_id IN (SELECT id FROM speaker_profile WHERE id=? OR name=? OR (?='self' AND is_self=1))) ORDER BY m.started_at DESC,m.id DESC",
                arrayOf(VERSION, after.toString(), before.toString(), speaker, speaker, speaker, speaker)).use { cursor ->
                while (cursor.moveToNext()) {
                    val status = cursor.getString(7).let { if(it == "matched" && cursor.isNull(9)) "unidentified" else it }
                    val row = MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4),
                        com.locusable.admh.speaker.SpeakerMatch(cursor.getString(6),status,cursor.getFloat(8)),cursor.getString(9),cursor.getInt(10)==1)
                    val hits = terms.count { row.text.contains(it, ignoreCase = true) }
                    if (row.text.contains(query.trim(), ignoreCase = true) || hits > 0)
                        lexical.add(row to (hits + if (row.text.contains(query.trim(), ignoreCase = true)) 1000 else 0))
                    if (vector != null && !cursor.isNull(5)) {
                        val bytes = cursor.getBlob(5)
                        if (bytes.size == vector.size * 4) {
                            val buffer = ByteBuffer.wrap(bytes)
                            val score = CardMemoryRepository.cosine(vector, FloatArray(vector.size) { buffer.float })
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

class MemoryVectorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            if (EmbeddingModelStore.get(applicationContext).state.value != EmbeddingModelState.Ready) return@withContext Result.success()
            for (memory in MemoryVectors.pending(applicationContext)) {
                ensureActive()
                val vector = SymbolMatcher.embedContent(applicationContext, memory.text) ?: return@withContext Result.retry()
                MemoryVectors.save(applicationContext, memory, vector)
            }
            if (MemoryVectors.pending(applicationContext).isNotEmpty()) enqueue(applicationContext)
            Result.success()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { Result.retry() }
        catch (_: LinkageError) { Result.retry() }
    }
    companion object {
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("memory-vectors", ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<MemoryVectorWorker>().build())
        }
    }
}
