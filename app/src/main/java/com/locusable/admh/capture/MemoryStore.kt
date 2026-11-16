package com.locusable.admh.capture

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.data.inTransaction
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal fun SQLiteDatabase.createMemoryTables() {
    execSQL("CREATE TABLE ambient_memory (id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL, text TEXT NOT NULL, summary_id TEXT)")
    execSQL("CREATE INDEX ambient_memory_time ON ambient_memory(started_at, id)")
    execSQL("CREATE INDEX ambient_memory_pending ON ambient_memory(ended_at, id) WHERE summary_id IS NULL")
    execSQL("CREATE TABLE memory_summary (id TEXT PRIMARY KEY NOT NULL, memory_ids TEXT NOT NULL, input TEXT NOT NULL, created_at INTEGER NOT NULL, completed_at INTEGER, error TEXT NOT NULL DEFAULT '')")
    execSQL("CREATE INDEX memory_summary_pending ON memory_summary(created_at, id) WHERE completed_at IS NULL")
}

internal data class MemorySegment(val id: String, val sessionId: String, val startedAt: Long, val endedAt: Long, val text: String, val speaker: com.locusable.admh.speaker.SpeakerMatch = com.locusable.admh.speaker.SpeakerMatch(), val speakerName: String? = null, val speakerIsSelf: Boolean = false) {
    fun json(full: Boolean = true) = JSONObject().put("id", id).put("session_id", sessionId).put("started_at", startedAt)
        .put("speaker", speaker.json().put("name", speakerName ?: JSONObject.NULL).put("is_self", speakerIsSelf)).put("ended_at", endedAt).put("text", if (full) text else text.take(500)).put("truncated", !full && text.length > 500)
}
internal data class SummaryBatch(val id: String, val ids: List<String>, val input: String, val createdAt: Long)
internal data class SummaryStatus(val pending: Boolean = false, val error: String = "")

internal object MemoryStore {
    val changes = MutableStateFlow(0L)
    suspend fun status(context: Context): SummaryStatus = HarnessStore.locked(context) { db ->
        val error = db.rawQuery("SELECT error FROM memory_summary WHERE completed_at IS NULL ORDER BY created_at, id LIMIT 1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val pending = db.rawQuery("SELECT 1 FROM ambient_memory WHERE summary_id IS NULL LIMIT 1", null).use { it.moveToFirst() }
        SummaryStatus(pending || error != null, error.orEmpty())
    }
    suspend fun failed(context: Context, batch: SummaryBatch, message: String) = HarnessStore.locked(context) { db ->
        db.execSQL("UPDATE memory_summary SET error = ? WHERE id = ? AND completed_at IS NULL", arrayOf(message.take(500), batch.id))
        changes.value++
    }
    suspend fun exists(context: Context, id: String) = HarnessStore.locked(context) { db -> read(db, id) != null }
    suspend fun save(context: Context, segment: MemorySegment) = saveSegments(context, listOf(segment))
    suspend fun saveSegments(context: Context, segments: List<MemorySegment>) {
        if (segments.isEmpty()) return
        val changed = HarnessStore.locked(context) { db -> db.inTransaction {
        val before = android.database.DatabaseUtils.longForQuery(db, "SELECT total_changes()", null)
        segments.forEach { segment ->
        require(segment.text.isNotBlank() && segment.endedAt >= segment.startedAt)
        db.execSQL("INSERT OR IGNORE INTO ambient_memory(id, session_id, started_at, ended_at, text, speaker_id, speaker_status, speaker_score) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf(segment.id, segment.sessionId, segment.startedAt, segment.endedAt, segment.text, segment.speaker.id?.takeIf { id -> db.rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(id)).use { it.moveToFirst() } }, segment.speaker.status, segment.speaker.score))
        }
        android.database.DatabaseUtils.longForQuery(db, "SELECT total_changes()", null) > before
    } }
        if (changed) changes.value++
    }
    fun withSpeaker(db: SQLiteDatabase, row: MemorySegment): MemorySegment = db.rawQuery(
        "SELECT m.speaker_id,m.speaker_status,m.speaker_score,p.name,p.is_self FROM ambient_memory m LEFT JOIN speaker_profile p ON p.id=m.speaker_id WHERE m.id=?", arrayOf(row.id)).use { c ->
        if (!c.moveToFirst()) row else {
            val status = c.getString(1).let { if (it == "matched" && c.isNull(3)) "unidentified" else it }
            row.copy(speaker = com.locusable.admh.speaker.SpeakerMatch(c.getString(0),status,c.getFloat(2)), speakerName=c.getString(3), speakerIsSelf=c.getInt(4)==1)
        }
    }
    fun read(db: SQLiteDatabase, id: String): MemorySegment? = db.rawQuery(
        "SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE id = ?", arrayOf(id)
    ).use { if (it.moveToFirst()) withSpeaker(db, MemorySegment(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3), it.getString(4))) else null }
    suspend fun list(context: Context, query: String = "", before: Long = Long.MAX_VALUE, beforeId: String = "\uffff"): List<MemorySegment> = HarnessStore.locked(context) { db ->
        require(query.length <= 300)
        db.rawQuery("SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE (started_at < ? OR (started_at = ? AND id < ?)) AND instr(lower(text), lower(?)) > 0 ORDER BY started_at DESC, id DESC LIMIT 50",
            arrayOf(before.toString(), before.toString(), beforeId, query)).use { cursor -> buildList {
            while (cursor.moveToNext()) add(withSpeaker(db, MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4))))
        } }
    }
    fun search(db: SQLiteDatabase, query: String, after: Long, before: Long, offset: Int, limit: Int, speaker: String = ""): List<MemorySegment> {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..51)
        return db.rawQuery("SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE started_at >= ? AND started_at < ? AND instr(lower(text), lower(?)) > 0 AND (?='' OR speaker_id IN (SELECT id FROM speaker_profile WHERE id=? OR name=? OR (?='self' AND is_self=1))) ORDER BY started_at DESC, id DESC LIMIT ? OFFSET ?",
            arrayOf(after.toString(), before.toString(), query, speaker, speaker, speaker, speaker, limit.toString(), offset.toString())).use { cursor ->
            buildList { while (cursor.moveToNext()) add(withSpeaker(db, MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4)))) }
        }
    }
    suspend fun nextBatch(context: Context, cutoff: Long): SummaryBatch? = HarnessStore.locked(context) { db -> db.inTransaction {
        rawQuery("SELECT id, memory_ids, input, created_at FROM memory_summary WHERE completed_at IS NULL ORDER BY created_at, id LIMIT 1", null).use {
            if (it.moveToFirst()) return@inTransaction SummaryBatch(it.getString(0), JSONArray(it.getString(1)).let { ids -> (0 until ids.length()).map { ids.getString(it) } }, it.getString(2), it.getLong(3))
        }
        val memories = rawQuery("SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE summary_id IS NULL AND ended_at <= ? ORDER BY ended_at, id LIMIT 120", arrayOf(cutoff.toString())).use { cursor ->
            val selected = mutableListOf<MemorySegment>()
            var characters = 0
            while (cursor.moveToNext()) {
                val text = cursor.getString(4)
                if (selected.isNotEmpty() && characters + text.length > 30_000) break
                selected.add(withSpeaker(db, MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), text)))
                characters += text.length
            }
            selected
        }
        if (memories.isEmpty()) return@inTransaction null
        val id = UUID.randomUUID().toString()
        val input = JSONArray(memories.map { it.json() }).toString()
        val ids = memories.map { it.id }
        execSQL("INSERT INTO memory_summary(id, memory_ids, input, created_at) VALUES (?, ?, ?, ?)", arrayOf(id, JSONArray(ids).toString(), input, cutoff))
        ids.forEach { execSQL("UPDATE ambient_memory SET summary_id = ? WHERE id = ? AND summary_id IS NULL", arrayOf(id, it)) }
        SummaryBatch(id, ids, input, cutoff)
    } }
    suspend fun commit(context: Context, batch: SummaryBatch, cards: List<JSONObject>) = HarnessStore.locked(context) { db -> db.inTransaction {
        val pending = rawQuery("SELECT completed_at FROM memory_summary WHERE id = ?", arrayOf(batch.id)).use { it.moveToFirst() && it.isNull(0) }
        if (!pending) return@inTransaction
        val records = cards.mapIndexed { index, card ->
            val id = "${batch.createdAt}-${UUID.nameUUIDFromBytes("${batch.id}:$index".toByteArray())}"
            id to JSONObject(card.toString()).put("id", id).put("createdAt", batch.createdAt).put("schemaVersion", 2)
                .put("aiState", "ready").put("revision", 0).put("archived", false).put("vectorEligible", true)
                .put("automaticColor", true).put("zoneId", java.time.ZoneId.systemDefault().id).put("summaryId", batch.id)
        }.toMap()
        RecordStorage.database(context).saveAll(records)
        execSQL("UPDATE memory_summary SET completed_at = ?, error = '' WHERE id = ?", arrayOf(System.currentTimeMillis(), batch.id))
        records.keys.forEach { RecordStorage.markChanged(context, it) }
        changes.value++
    } }
}
