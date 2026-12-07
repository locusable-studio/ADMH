package com.locusable.admh.data.memory

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryCardBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.SummaryBatch
import com.locusable.admh.domain.memory.SummaryStatus
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.speaker.SpeakerStore
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

internal fun SQLiteDatabase.createMemoryTables() {
    execSQL("CREATE TABLE ambient_memory (id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL, text TEXT NOT NULL, summary_id TEXT, audio_tags TEXT)")
    execSQL("CREATE INDEX ambient_memory_time ON ambient_memory(started_at, id)")
    execSQL("CREATE INDEX ambient_memory_pending ON ambient_memory(ended_at, id) WHERE summary_id IS NULL")
    execSQL("CREATE TABLE memory_summary (id TEXT PRIMARY KEY NOT NULL, memory_ids TEXT NOT NULL, input TEXT NOT NULL, created_at INTEGER NOT NULL, completed_at INTEGER, error TEXT NOT NULL DEFAULT '')")
    execSQL("CREATE INDEX memory_summary_pending ON memory_summary(created_at, id) WHERE completed_at IS NULL")
}

internal object MemoryStore {
    val changes = MutableStateFlow(0L)
    suspend fun status(context: Context): SummaryStatus = SessionStore.locked(context) { db ->
        val error = db.rawQuery("SELECT error FROM memory_summary WHERE completed_at IS NULL ORDER BY created_at, id LIMIT 1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        val pending = db.rawQuery("SELECT 1 FROM ambient_memory WHERE summary_id IS NULL LIMIT 1", null).use { it.moveToFirst() }
        SummaryStatus(pending || error != null, error.orEmpty())
    }
    suspend fun failed(context: Context, batch: SummaryBatch, message: String, shrink: Boolean) = SessionStore.locked(context) { db ->
        db.inTransaction {
            val changed = db.compileStatement("UPDATE memory_summary SET error=? WHERE id=? AND completed_at IS NULL").use {
                it.bindString(1, message.take(500))
                it.bindString(2, batch.id)
                it.executeUpdateDelete()
            }
            if (changed == 0 || !shrink) return@inTransaction
            val checkpoint = UUID.nameUUIDFromBytes(batch.checkpointKey.toByteArray(Charsets.UTF_8)).toString()
            execSQL("DELETE FROM agent_task_session WHERE id=? AND receipt IS NULL", arrayOf(checkpoint))
            if (batch.ids.size < 2) return@inTransaction
            val keep = batch.ids.take(batch.ids.size / 2)
            val input = JSONArray(keep.map { checkNotNull(read(this, it)).json() })
            execSQL("UPDATE memory_summary SET memory_ids=?,input=? WHERE id=?", arrayOf(JSONArray(keep).toString(), input.toString(), batch.id))
            batch.ids.drop(keep.size).forEach {
                execSQL("UPDATE ambient_memory SET summary_id=NULL WHERE id=? AND summary_id=?", arrayOf(it, batch.id))
            }
        }
        changes.value++
    }
    suspend fun hasOverdueExtraction(context: Context, cutoff: Long): Boolean = SessionStore.locked(context) { db ->
        db.rawQuery("""SELECT 1 FROM ambient_memory WHERE summary_id IS NULL AND ended_at<=?
            UNION ALL SELECT 1 FROM memory_summary WHERE completed_at IS NULL AND created_at<=? LIMIT 1""",
            arrayOf(cutoff.toString(), cutoff.toString())).use { it.moveToFirst() }
    }

    suspend fun exists(context: Context, id: String) = SessionStore.locked(context) { db -> read(db, id) != null }
    suspend fun save(context: Context, segment: MemorySegment) { saveSegments(context, listOf(segment)) }

    /** Returns true if the insert queued a refreshed daily summary. */
    suspend fun saveSegments(context: Context, segments: List<MemorySegment>): Boolean {
        val content = segments.filter { hasTranscriptContent(it.text) }
        if (content.isEmpty()) return false
        val (changed, summariesChanged) = SessionStore.locked(context) { db -> db.inTransaction {
            val before = android.database.DatabaseUtils.longForQuery(db, "SELECT total_changes()", null)
            content.forEach { segment ->
                require(segment.text.isNotBlank() && segment.endedAt >= segment.startedAt)
                val speakerId = segment.speaker.id?.takeIf { id ->
                    rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(id)).use { it.moveToFirst() }
                }
                execSQL("INSERT OR IGNORE INTO ambient_memory(id, session_id, started_at, ended_at, text, speaker_id, speaker_status, speaker_score, audio_tags, speaker_self_coverage) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    arrayOf(segment.id, segment.sessionId, segment.startedAt, segment.endedAt, segment.text, speakerId,
                        segment.speaker.status, segment.speaker.score, segment.audioTags?.json()?.toString(), segment.speaker.selfCoverage))
            }
            val inserted = android.database.DatabaseUtils.longForQuery(db, "SELECT total_changes()", null) > before
            inserted to (inserted && DailyMemoryStore.refreshAfterTranscription(this, content, System.currentTimeMillis(), ZoneId.systemDefault()))
        } }
        if (changed) changes.update { it + 1 }
        if (summariesChanged) DailyMemoryStore.changes.update { it + 1 }
        return summariesChanged
    }
    suspend fun matchedSelfSourceIds(context: Context, sourceIds: Set<String>): Set<String> {
        if (sourceIds.isEmpty()) return emptySet()
        return SessionStore.readSnapshot(context) { db ->
            buildSet {
                for (ids in sourceIds.chunked(500)) {
                    val binds = ids.joinToString(",") { "?" }
                    db.rawQuery("SELECT m.id FROM ambient_memory m WHERE m.id IN ($binds) AND $matchedSelfSource",
                        ids.toTypedArray()).use { rows ->
                        while (rows.moveToNext()) add(rows.getString(0))
                    }
                }
            }
        }
    }

    internal const val matchedSelfSource = """m.speaker_status='matched' AND m.speaker_id IN (
        SELECT id FROM speaker_profile WHERE id='${SpeakerStore.SELF_ID}' AND is_self=1 AND model_version='${SpeakerModelStore.VERSION}'
    )"""

    internal fun timelineOriginals(
        db: SQLiteDatabase, after: Long, until: Long, before: Long, beforeId: String, query: String,
    ): List<MemorySegment> = db.rawQuery("""
        SELECT m.id, m.session_id, m.started_at, m.ended_at, m.text,
               m.speaker_id, m.speaker_status, m.speaker_score, p.name, p.is_self, m.audio_tags, m.speaker_self_coverage
        FROM ambient_memory m LEFT JOIN speaker_profile p ON p.id = m.speaker_id AND p.id = '${SpeakerStore.SELF_ID}' AND p.model_version = '${SpeakerModelStore.VERSION}'
        WHERE m.started_at >= ? AND m.started_at < ?
          AND (m.started_at, m.id) < (CAST(? AS INTEGER), ?)
          AND (? = '' OR instr(lower(m.text), lower(?)) > 0)
        ORDER BY m.started_at DESC, m.id DESC LIMIT 50
    """.trimIndent(), arrayOf(after.toString(), until.toString(), before.toString(), beforeId, query, query)).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val memory = MemorySegment(rows.getString(0), rows.getString(1), rows.getLong(2), rows.getLong(3), rows.getString(4))
                add(memory.withSpeakerColumns(rows, 5))
            }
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

    fun withSpeaker(db: SQLiteDatabase, row: MemorySegment): MemorySegment = db.rawQuery(
        "SELECT m.speaker_id,m.speaker_status,m.speaker_score,p.name,p.is_self,m.audio_tags,m.speaker_self_coverage FROM ambient_memory m LEFT JOIN speaker_profile p ON p.id=m.speaker_id AND p.id='${SpeakerStore.SELF_ID}' AND p.model_version='${SpeakerModelStore.VERSION}' WHERE m.id=?", arrayOf(row.id)).use { c ->
        if (c.moveToFirst()) row.withSpeakerColumns(c, 0) else row
    }
    fun read(db: SQLiteDatabase, id: String): MemorySegment? = db.rawQuery(
        "SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE id = ?", arrayOf(id)
    ).use { if (it.moveToFirst()) withSpeaker(db, MemorySegment(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3), it.getString(4))) else null }
    suspend fun list(context: Context, query: String = "", before: Long = Long.MAX_VALUE, beforeId: String = "\uffff"): List<MemorySegment> = SessionStore.locked(context) { db ->
        require(query.length <= 300)
        db.rawQuery("SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE (started_at < ? OR (started_at = ? AND id < ?)) AND instr(lower(text), lower(?)) > 0 ORDER BY started_at DESC, id DESC LIMIT 50",
            arrayOf(before.toString(), before.toString(), beforeId, query)).use { cursor -> buildList {
            while (cursor.moveToNext()) add(withSpeaker(db, MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4))))
        } }
    }
    fun search(db: SQLiteDatabase, query: String, after: Long, before: Long, offset: Int, limit: Int,
        speaker: String = "", endedBy: Long = Long.MAX_VALUE): List<MemorySegment> {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..101)
        return db.rawQuery("SELECT id, session_id, started_at, ended_at, text FROM ambient_memory WHERE started_at >= ? AND started_at < ? AND ended_at <= ? AND instr(lower(text), lower(?)) > 0 AND (?='' OR speaker_id IN (SELECT id FROM speaker_profile WHERE id='${SpeakerStore.SELF_ID}' AND model_version='${SpeakerModelStore.VERSION}' AND (?='self' OR id=? OR name=?))) ORDER BY started_at DESC, id DESC LIMIT ? OFFSET ?",
            arrayOf(after.toString(), before.toString(), endedBy.toString(), query, speaker, speaker, speaker, speaker, limit.toString(), offset.toString())).use { cursor ->
            buildList { while (cursor.moveToNext()) add(withSpeaker(db, MemorySegment(cursor.getString(0), cursor.getString(1), cursor.getLong(2), cursor.getLong(3), cursor.getString(4)))) }
        }
    }
    suspend fun nextBatch(context: Context, cutoff: Long): SummaryBatch? = SessionStore.locked(context) { db -> db.inTransaction {
        rawQuery("SELECT id, memory_ids, input, created_at FROM memory_summary WHERE completed_at IS NULL ORDER BY created_at, id LIMIT 1", null).use {
            if (it.moveToFirst()) {
                val id = it.getString(0)
                val ids = JSONArray(it.getString(1))
                val rows = (0 until ids.length()).map { index -> checkNotNull(read(this, ids.getString(index))) }
                val selected = MemoryCardBatch.select(rows)
                val keep = selected.map { row -> row.id }.toSet()
                val input = JSONArray(selected.map { row -> row.json() }).toString()
                if (selected.size != rows.size) {
                    rows.filter { row -> row.id !in keep }.forEach { row ->
                        execSQL("UPDATE ambient_memory SET summary_id=NULL WHERE id=? AND summary_id=?", arrayOf(row.id, id))
                    }
                    execSQL("UPDATE memory_summary SET memory_ids=?,input=? WHERE id=?", arrayOf(JSONArray(keep.toList()).toString(), input, id))
                }
                return@inTransaction SummaryBatch(id, selected.map { row -> row.id }, input, it.getLong(3))
            }
        }
        val memories = rawQuery("SELECT id FROM ambient_memory WHERE summary_id IS NULL AND ended_at <= ? ORDER BY started_at, id LIMIT ?",
            arrayOf(cutoff.toString(), MemoryCardBatch.MAX_ROWS.toString())).use { cursor ->
            val rows = buildList { while (cursor.moveToNext()) add(checkNotNull(read(this@inTransaction, cursor.getString(0)))) }
            MemoryCardBatch.select(rows)
        }

        if (memories.isEmpty()) return@inTransaction null
        val id = UUID.randomUUID().toString()
        val input = JSONArray(memories.map { it.json() }).toString()
        val ids = memories.map { it.id }
        execSQL("INSERT INTO memory_summary(id, memory_ids, input, created_at) VALUES (?, ?, ?, ?)", arrayOf(id, JSONArray(ids).toString(), input, cutoff))
        ids.forEach { execSQL("UPDATE ambient_memory SET summary_id = ? WHERE id = ? AND summary_id IS NULL", arrayOf(id, it)) }
        SummaryBatch(id, ids, input, cutoff)
    } }
    suspend fun commit(context: Context, batch: SummaryBatch, cards: List<JSONObject>, onCommitted: android.database.sqlite.SQLiteDatabase.() -> Unit = {}): List<String> =
        SessionStore.locked(context) { db -> db.inTransaction {
        val pending = rawQuery("SELECT completed_at FROM memory_summary WHERE id = ?", arrayOf(batch.id)).use { it.moveToFirst() && it.isNull(0) }
        if (!pending) { onCommitted(); return@inTransaction emptyList<String>() }
        require(cards.mapNotNull { it.optString("_target").takeIf(String::isNotBlank) }.let { it.size == it.distinct().size })
        val records = cards.mapIndexed { index, card ->
            val sourceIds = card.getJSONArray("memorySources")
            require(sourceIds.length() > 0)
            val sources = (0 until sourceIds.length()).map { sourceIndex ->
                val sourceId = sourceIds.getString(sourceIndex)
                require(sourceId in batch.ids)
                checkNotNull(read(this, sourceId))
            }
            val sourceAt = sources.minOf { it.startedAt }
            MemoryCardBatch.requireSameDay(sourceAt, sources.map { it.startedAt })
            val target = card.optString("_target")
            if (target.isNotBlank()) {
                val previous = requireNotNull(RecordStorage.database(context).read(target)) { "原卡片已删除，请重新提取" }
                MemoryCardBatch.requireSameDay(previous.getLong("createdAt"), sources.map { it.startedAt })
                return@mapIndexed target to com.locusable.admh.domain.memory.MemoryCardUpdate.merge(previous, card).put("updatedAt", System.currentTimeMillis()).put("automaticUpdatedRevision", previous.optInt("revision") + 1)
            }
            val id = "${sourceAt}-${UUID.nameUUIDFromBytes("${batch.id}:$index".toByteArray())}"
            id to JSONObject(card.toString()).put("id", id).put("createdAt", sourceAt).put("schemaVersion", 2)
                .put("aiState", "ready").put("revision", 0).put("archived", false).put("vectorEligible", true)
                .put("zoneId", java.time.ZoneId.systemDefault().id).put("summaryId", batch.id)
        }.toMap()
        val automaticReminders = com.locusable.admh.data.settings.AutomaticReminderPreferences.enabled(context) &&
            com.locusable.admh.reminders.ReminderManager.notificationsAllowed(context)
        val now = System.currentTimeMillis()
        records.filterKeys { id -> cards.none { it.optString("_target") == id } }.values.forEach { card ->
            com.locusable.admh.domain.memory.AutomaticMemoryReminder.apply(card, automaticReminders, now)
        }
        RecordStorage.database(context).saveAll(records)
        execSQL("UPDATE memory_summary SET completed_at = ?, error = '' WHERE id = ?", arrayOf(System.currentTimeMillis(), batch.id))
        onCommitted()
        records.keys.forEach { RecordStorage.markChanged(context, it) }
        changes.value++
        records.keys.toList()
    } }
}
