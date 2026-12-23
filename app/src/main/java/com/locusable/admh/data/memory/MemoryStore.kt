package com.locusable.admh.data.memory

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.core.content.contentValuesOf
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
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
    val journalArrivals = MutableStateFlow(0L)
    suspend fun save(context: Context, segment: MemorySegment) { saveSegments(context, listOf(segment)) }
    suspend fun saveSegments(context: Context, segments: List<MemorySegment>): Boolean {
        val content = segments.filter { hasTranscriptContent(it.text) }
        if (content.isEmpty()) return false
        var enqueued = false
        val changed = SessionStore.locked(context) { db -> db.inTransaction {
            var inserted = false
            content.forEach { segment ->
                val eligible = segment.eligibleForAi
                require(segment.text.isNotBlank() && segment.endedAt >= segment.startedAt)
                val speakerId = segment.speaker.id?.takeIf { id ->
                    rawQuery("SELECT 1 FROM speaker_profile WHERE record_key=?", arrayOf(id)).use { it.moveToFirst() }
                }
                val values = contentValuesOf(
                    "record_key" to segment.id, "session_id" to segment.sessionId, "started_at" to segment.startedAt,
                    "ended_at" to segment.endedAt, "text" to segment.text, "speaker_id" to speakerId,
                    "speaker_status" to segment.speaker.status, "speaker_score" to segment.speaker.score,
                    "audio_tags" to segment.audioTags?.json()?.toString(),
                    "speaker_self_coverage" to segment.speaker.selfCoverage, "low_info" to if (eligible) 0 else 1,
                )
                if (insertWithOnConflict("ambient_memory",null,values,SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                    inserted = true
                    if (eligible) enqueued = true
                }
            }
            inserted
        } }
        if (changed) changes.update { it + 1 }
        if (enqueued) journalArrivals.update { it + 1 }
        return changed
    }

    fun readForAi(db: SQLiteDatabase, id: String): MemorySegment? =
        read(db,id)?.takeIf { it.eligibleForAi }

    private fun MemorySegment.withSpeakerColumns(cursor: Cursor, offset: Int): MemorySegment {
        val name = cursor.getString(offset + 3)
        val status = cursor.getString(offset + 1).let { if (it == "matched" && name == null) "unidentified" else it }
        return copy(
            speaker = com.locusable.admh.speaker.SpeakerMatch(
                cursor.getString(offset), status, cursor.getFloat(offset + 2),
                selfCoverage = if (cursor.isNull(offset + 6)) null else cursor.getFloat(offset + 6),
            ),
            speakerName = name,
            lowInfo = cursor.getInt(offset + 7) != 0,
            speakerIsSelf = cursor.getInt(offset + 4) == 1,
            audioTags = cursor.getString(offset + 5)?.let { com.locusable.admh.domain.memory.AudioTags.fromJson(JSONObject(it)) },
        )
    }

    private const val speakerFields = "m.speaker_id,m.speaker_status,m.speaker_score,p.name,p.is_self,m.audio_tags,m.speaker_self_coverage,m.low_info"
    private val speakerJoin = """FROM ambient_memory m LEFT JOIN speaker_profile p ON p.record_key=m.speaker_id
        AND p.record_key='${SpeakerStore.SELF_ID}' AND p.model_version='${SpeakerModelStore.VERSION}'"""

    private fun withSpeaker(db: SQLiteDatabase, row: MemorySegment): MemorySegment = db.rawQuery(
        "SELECT $speakerFields $speakerJoin WHERE m.record_key=?", arrayOf(row.id)).use { c ->
        if (c.moveToFirst()) row.withSpeakerColumns(c, 0) else row
    }

    // Never decide continuity from a truncated middle of the conversation.
    fun intervening(db: SQLiteDatabase, ids: List<String>, cutoff: Long): List<MemorySegment>? {
        if (ids.isEmpty()) return emptyList()
        if (ids.size > JournalWork.BATCH_LIMIT) return null
        val marks = ids.joinToString(",") { "?" }
        return db.rawQuery("""SELECT m.record_key,m.session_id,m.started_at,m.ended_at,m.text,$speakerFields
            $speakerJoin WHERE m.record_key IN ($marks) ORDER BY m.started_at,m.record_key""",ids.toTypedArray()).use { c ->
            val rows = mutableListOf<MemorySegment>()
            var remaining = JournalWork.TEXT_LIMIT
            while (c.moveToNext()) {
                val row = MemorySegment(c.getString(0),c.getString(1),c.getLong(2),c.getLong(3),c.getString(4))
                    .withSpeakerColumns(c,5)
                if (!row.eligibleForAi) continue
                remaining -= row.text.length
                if (remaining < 0 || row.endedAt > cutoff) return null
                rows.add(row)
            }
            rows
        }
    }

    fun read(db: SQLiteDatabase, id: String): MemorySegment? = db.rawQuery(
        "SELECT record_key, session_id, started_at, ended_at, text FROM ambient_memory WHERE record_key = ?", arrayOf(id)
    ).use { if (it.moveToFirst()) withSpeaker(db, MemorySegment(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3), it.getString(4))) else null }
    fun neighbors(db: SQLiteDatabase, center: MemorySegment, cutoff: Long): List<MemorySegment> {
        if (!center.eligibleForAi) return emptyList()
        fun side(before: Boolean): List<MemorySegment> {
            val op = if (before) "<" else ">"
            val order = if (before) "DESC" else "ASC"
            return db.rawQuery("""
                SELECT record_key FROM ambient_memory WHERE session_id=? AND low_info=0 AND started_at BETWEEN ? AND ? AND ended_at<=?
                AND (started_at $op ? OR (started_at=? AND record_key $op ?))
                ORDER BY started_at $order, record_key $order
            """, arrayOf(center.sessionId, (center.startedAt - 120_000).toString(), (center.endedAt + 120_000).toString(),
                cutoff.toString(), center.startedAt.toString(), center.startedAt.toString(), center.id)).use { cursor ->
                buildList { while (size < 3 && cursor.moveToNext()) readForAi(db, cursor.getString(0))?.let { add(it) } }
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
        val names = JournalStore.searchNames(db,entityText(query)).map(::entityText).distinct()
        val gap = Regex("""(?<=[\u3400-\u9fff])(?=[\u3400-\u9fff])""")
        if (names.none(gap::containsMatchIn)) {
            return transcriptRows(db,transcriptFilter(names),arrayOf(*names.toTypedArray(),limit.toString()))
        }
        // Filter on an uninterrupted part in SQLite. Check the full name before counting a match.
        val parts = names.map { gap.split(it).maxBy(String::length) }.distinct()
        return db.rawQuery("""SELECT record_key,text FROM ambient_memory WHERE ${transcriptFilter(parts)}
            ORDER BY started_at DESC,record_key DESC""",parts.toTypedArray()).use { cursor ->
            buildList {
                while (size < limit && cursor.moveToNext()) {
                    val text = entityText(cursor.getString(1))
                    if (names.any { text.contains(it,true) }) read(db,cursor.getString(0))?.let(::add)
                }
            }
        }
    }

    private fun transcriptRows(db: SQLiteDatabase, filter: String, args: Array<String>) =
        db.rawQuery("""SELECT record_key FROM ambient_memory WHERE $filter
            ORDER BY started_at DESC,record_key DESC LIMIT ?""",args).use { rows ->
            buildList { while (rows.moveToNext()) read(db,rows.getString(0))?.let(::add) }
        }

    fun visibleStats(db: SQLiteDatabase, range: Pair<Long,Long>, endedBy: Long): Pair<Int,Long?> =
        db.rawQuery("""SELECT started_at,text FROM ambient_memory
            WHERE started_at>=? AND started_at<? AND low_info=0 AND ended_at<=?""",
            arrayOf(range.first.toString(),range.second.toString(),endedBy.toString())).use { cursor ->
            var count = 0
            var latest: Long? = null
            while (cursor.moveToNext()) {
                val at = cursor.getLong(0)
                if (isLowInformationTranscript(cursor.getString(1))) continue
                count++
                latest = maxOf(at,latest ?: at)
            }
            count to latest
        }

    fun search(db: SQLiteDatabase, query: String, after: Long, before: Long, offset: Int, limit: Int,
        speaker: String = "", endedBy: Long = Long.MAX_VALUE, ascending: Boolean = false): List<MemorySegment> {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..101)
        val names = JournalStore.searchNames(db,query)
        val order = if (ascending) "ASC" else "DESC"
        return db.rawQuery("SELECT record_key, session_id, started_at, ended_at, text FROM ambient_memory WHERE started_at >= ? AND started_at < ? AND ended_at <= ? AND low_info=0 AND ${transcriptFilter(names)} AND (? != 'self' OR speaker_status='matched') AND (?='' OR speaker_id IN (SELECT record_key FROM speaker_profile WHERE record_key='${SpeakerStore.SELF_ID}' AND model_version='${SpeakerModelStore.VERSION}' AND is_self=1 AND (?='self' OR record_key=? OR name=?))) ORDER BY started_at $order, record_key $order",
            arrayOf(after.toString(), before.toString(), endedBy.toString(), *names.toTypedArray(), speaker, speaker, speaker, speaker, speaker)).use { cursor ->
            var skip = offset
            buildList {
                while (size < limit && cursor.moveToNext()) {
                    val row = MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2),
                        cursor.getLong(3), cursor.getString(4))
                    if (!row.eligibleForAi) continue
                    if (skip > 0) skip-- else add(withSpeaker(db, row))
                }
            }
        }
    }
}
