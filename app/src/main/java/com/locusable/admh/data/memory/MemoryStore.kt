package com.locusable.admh.data.memory

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.journalInterval
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.domain.text.isLowInformationTranscript
import com.locusable.admh.speaker.SpeakerStore
import com.locusable.admh.speaker.SpeakerModelStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal fun SQLiteDatabase.createMemoryTables() {
    execSQL("CREATE TABLE ambient_memory (id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL, text TEXT NOT NULL, audio_tags TEXT, low_info INTEGER NOT NULL DEFAULT 0)")
    execSQL("CREATE INDEX ambient_memory_time ON ambient_memory(started_at, id)")
}

internal object MemoryStore {
    val changes = MutableStateFlow(0L)
    suspend fun save(context: Context, segment: MemorySegment) { saveSegments(context, listOf(segment)) }
    suspend fun saveSegments(context: Context, segments: List<MemorySegment>): Boolean {
        val content = segments.filter { hasTranscriptContent(it.text) }
        if (content.isEmpty()) return false
        val changed = SessionStore.locked(context) { db -> db.inTransaction {
            val before = android.database.DatabaseUtils.longForQuery(db, "SELECT total_changes()", null)
            content.forEach { segment ->
                val lowInfo = if (isLowInformationTranscript(segment.text)) 1 else 0
                require(segment.text.isNotBlank() && segment.endedAt >= segment.startedAt)
                val speakerId = segment.speaker.id?.takeIf { id ->
                    rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(id)).use { it.moveToFirst() }
                }
                execSQL("INSERT OR IGNORE INTO ambient_memory(id, session_id, started_at, ended_at, text, speaker_id, speaker_status, speaker_score, audio_tags, speaker_self_coverage, low_info) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(segment.id, segment.sessionId, segment.startedAt, segment.endedAt, segment.text, speakerId,
                        segment.speaker.status, segment.speaker.score, segment.audioTags?.json()?.toString(), segment.speaker.selfCoverage, lowInfo))
                if (android.database.DatabaseUtils.longForQuery(db, "SELECT changes()", null) == 1L)
                    queueReplies(db, segment, lowInfo == 1)
            }
            android.database.DatabaseUtils.longForQuery(db, "SELECT total_changes()", null) > before
        } }
        if (changed) changes.update { it + 1 }
        return changed
    }
    // An isolated filler stays searchable. A nearby reply can supply direct evidence,
    // even if its question has already been filed or the two arrived in reverse order.
    private fun queueReplies(db: SQLiteDatabase, row: MemorySegment, short: Boolean) {
        val (start,end) = journalInterval(row.startedAt)
        if (short) {
            db.execSQL("""INSERT OR IGNORE INTO journal_pending(memory_id,started_at)
                SELECT ?,? WHERE EXISTS (SELECT 1 FROM ambient_memory WHERE session_id=? AND low_info=0
                AND started_at BETWEEN ? AND ? AND ended_at BETWEEN ? AND ?)""",
                arrayOf<Any>(row.id,row.startedAt,row.sessionId,maxOf(start,row.startedAt-120000),
                    row.startedAt,row.startedAt-15000,row.startedAt))
        } else {
            db.execSQL("""INSERT OR IGNORE INTO journal_pending(memory_id,started_at)
                SELECT id,started_at FROM ambient_memory m WHERE session_id=? AND low_info=1
                AND started_at BETWEEN ? AND ?
                AND NOT EXISTS (SELECT 1 FROM journal_skipped WHERE memory_id=m.id)
                AND NOT EXISTS (SELECT 1 FROM block_source WHERE memory_id=m.id)""",
                arrayOf<Any>(row.sessionId,row.endedAt,minOf(end-1,row.endedAt+15000)))
        }
    }

    private fun MemorySegment.withSpeakerColumns(cursor: Cursor, offset: Int): MemorySegment {
        val name = cursor.getString(offset + 3)
        val status = cursor.getString(offset + 1).let { if (it == "matched" && name == null) "unidentified" else it }
        return copy(
            speaker = com.locusable.admh.speaker.SpeakerMatch(
                cursor.getString(offset), status, cursor.getFloat(offset + 2),
                selfCoverage = if (cursor.isNull(offset + 6)) null else cursor.getFloat(offset + 6),
            ),
            speakerName = name,
            speakerIsSelf = cursor.getInt(offset + 4) == 1,
            audioTags = cursor.getString(offset + 5)?.let { com.locusable.admh.domain.memory.AudioTags.fromJson(JSONObject(it)) },
        )
    }

    private fun withSpeaker(db: SQLiteDatabase, row: MemorySegment): MemorySegment = db.rawQuery(
        "SELECT m.speaker_id,m.speaker_status,m.speaker_score,p.name,p.is_self,m.audio_tags,m.speaker_self_coverage FROM ambient_memory m LEFT JOIN speaker_profile p ON p.id=m.speaker_id AND p.id='${SpeakerStore.SELF_ID}' AND p.model_version='${SpeakerModelStore.VERSION}' WHERE m.id=?", arrayOf(row.id)).use { c ->
        if (c.moveToFirst()) row.withSpeakerColumns(c, 0) else row
    }
    fun read(db: SQLiteDatabase, id: String): MemorySegment? = db.rawQuery(
        "SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE id = ?", arrayOf(id)
    ).use { if (it.moveToFirst()) withSpeaker(db, MemorySegment(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3), it.getString(4))) else null }
    fun neighbors(db: SQLiteDatabase, center: MemorySegment, cutoff: Long): List<MemorySegment> {
        fun side(before: Boolean): List<MemorySegment> {
            val op = if (before) "<" else ">"
            val order = if (before) "DESC" else "ASC"
            return db.rawQuery("""
                SELECT id FROM ambient_memory WHERE session_id=? AND started_at BETWEEN ? AND ? AND ended_at<=?
                AND (started_at $op ? OR (started_at=? AND id $op ?))
                ORDER BY started_at $order, id $order LIMIT 3
            """, arrayOf(center.sessionId, (center.startedAt - 120_000).toString(), (center.endedAt + 120_000).toString(),
                cutoff.toString(), center.startedAt.toString(), center.startedAt.toString(), center.id)).use { cursor ->
                buildList { while (cursor.moveToNext()) read(db, cursor.getString(0))?.let { add(it) } }
            }
        }
        return side(true).asReversed() + center + side(false)
    }

    private fun transcriptFilter(names: List<String>) =
        names.joinToString(" OR ","(",")") { "instr(lower(text),lower(?))>0" }

    fun transcripts(db: SQLiteDatabase, after: Long, before: Long, limit: Int,
        includeLowInfo: Boolean): List<MemorySegment> {
        val noiseFilter = if (includeLowInfo) "" else " AND low_info=0"
        return transcriptRows(db,"started_at>=? AND started_at<?$noiseFilter",
            arrayOf(after.toString(),before.toString(),limit.toString()))
    }

    fun searchTranscripts(db: SQLiteDatabase, query: String, limit: Int): List<MemorySegment> {
        require(query.isNotBlank())
        val names = JournalStore.searchNames(db,query)
        return transcriptRows(db,transcriptFilter(names),arrayOf(*names.toTypedArray(),limit.toString()))
    }

    private fun transcriptRows(db: SQLiteDatabase, filter: String, args: Array<String>) =
        db.rawQuery("""SELECT id FROM ambient_memory WHERE $filter
            ORDER BY started_at DESC,id DESC LIMIT ?""",args).use { rows ->
            buildList { while (rows.moveToNext()) read(db,rows.getString(0))?.let(::add) }
        }

    fun search(db: SQLiteDatabase, query: String, after: Long, before: Long, offset: Int, limit: Int,
        speaker: String = "", endedBy: Long = Long.MAX_VALUE, ascending: Boolean = false, includeLowInfo: Boolean = false): List<MemorySegment> {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..101)
        val names = JournalStore.searchNames(db,query)
        val order = if (ascending) "ASC" else "DESC"
        return db.rawQuery("SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE started_at >= ? AND started_at < ? AND ended_at <= ? ${if (includeLowInfo) "" else "AND low_info=0"} AND ${transcriptFilter(names)} AND (? != 'self' OR speaker_status='matched') AND (?='' OR speaker_id IN (SELECT id FROM speaker_profile WHERE id='${SpeakerStore.SELF_ID}' AND model_version='${SpeakerModelStore.VERSION}' AND is_self=1 AND (?='self' OR id=? OR name=?))) ORDER BY started_at $order, id $order LIMIT ? OFFSET ?",
            arrayOf(after.toString(), before.toString(), endedBy.toString(), *names.toTypedArray(), speaker, speaker, speaker, speaker, speaker, limit.toString(), offset.toString())).use { cursor ->
            buildList { while (cursor.moveToNext()) add(withSpeaker(db, MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4)))) }
        }
    }
}
