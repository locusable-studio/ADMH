package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.agent.ModelCallException
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.domain.memory.DailyMemorySummary
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_ROWS
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_CHARACTERS
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

internal fun SQLiteDatabase.createDailyMemorySummaries() {
    execSQL("""CREATE TABLE memory_day_summary (
        day TEXT NOT NULL, zone TEXT NOT NULL, queue_id INTEGER NOT NULL,
        cutoff INTEGER NOT NULL, source_count INTEGER NOT NULL, max_rowid INTEGER NOT NULL,
        revision INTEGER NOT NULL, state TEXT NOT NULL, cursor_at INTEGER NOT NULL DEFAULT -1,
        cursor_id TEXT NOT NULL DEFAULT '', draft TEXT, result TEXT, error TEXT NOT NULL DEFAULT '',
        PRIMARY KEY(day,zone))""")
    execSQL("CREATE INDEX memory_topic_day ON memory_topic(ended_at,started_at,id)")
    execSQL("CREATE INDEX memory_day_pending ON memory_day_summary(queue_id,day,zone) WHERE state='pending'")
}

internal class DailySnapshotChangedException : ModelCallException("Daily summary snapshot changed")

internal object DailyMemoryStore {
    val changes = MutableStateFlow(0L)
    suspend fun read(context: Context, day: MemoryDay): DailyMemorySummary? = SessionStore.read(context) { db ->
        db.rawQuery("SELECT cutoff,state,result,error FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(day.date.toString(),day.zone.id)).use {
            if (it.moveToFirst()) DailyMemorySummary(day,it.getLong(0),it.getString(1)=="pending",
                if(it.isNull(2)) null else JSONObject(it.getString(2)),it.getString(3)) else null
        }
    }

    private fun request(db: SQLiteDatabase, day: MemoryDay, cutoff: Long, selfSpeechChanged: Boolean = false): Boolean {
        require(cutoff >= day.start)
        val (count, maxRowId) = db.rawQuery("SELECT COUNT(*),COALESCE(MAX(rowid),0) FROM ambient_memory WHERE started_at>=? AND started_at<? AND ended_at<=?",
            arrayOf(day.start.toString(), day.end.toString(), cutoff.toString())).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        if (count == 0L) return false
        // Keep the last result visible until the refreshed snapshot is complete.
        db.execSQL("""INSERT INTO memory_day_summary(day,zone,queue_id,cutoff,source_count,max_rowid,revision,state)
            VALUES (?,?,?,?,?,?,1,'pending') ON CONFLICT(day,zone) DO UPDATE SET queue_id=excluded.queue_id,
            cutoff=excluded.cutoff,source_count=excluded.source_count,max_rowid=excluded.max_rowid,
            revision=memory_day_summary.revision+1,state='pending',cursor_at=-1,cursor_id='',draft=NULL,error=''
            WHERE memory_day_summary.cutoff<>excluded.cutoff OR memory_day_summary.source_count<>excluded.source_count
                OR memory_day_summary.max_rowid<>excluded.max_rowid OR ?=1
        """.trimIndent(), arrayOf(day.date.toString(), day.zone.id, cutoff, cutoff, count, maxRowId, if (selfSpeechChanged) 1 else 0))
        return android.database.DatabaseUtils.longForQuery(db, "SELECT changes()", null) != 0L
    }

    // Called in the same transaction as the transcript insert, so a crash cannot lose the refresh.
    internal fun refreshAfterTranscription(db: SQLiteDatabase, rows: List<MemorySegment>, now: Long, zone: ZoneId,
        selfSpeechChanged: Boolean = false): Boolean {
        if (rows.isEmpty()) return false
        val windows = linkedMapOf<MemoryDay, Long>()
        for (row in rows) {
            val day = MemoryDay(Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDate(), zone)
            val cutoff = day.summaryCutoff
            if (cutoff <= now && row.endedAt <= cutoff) windows[day] = cutoff
        }
        // Also refresh already-scheduled days if the device zone changed while audio was pending.
        val earliest = Instant.ofEpochMilli(rows.minOf { it.startedAt }).atOffset(ZoneOffset.MIN).toLocalDate()
        val latest = Instant.ofEpochMilli(rows.maxOf { it.startedAt }).atOffset(ZoneOffset.MAX).toLocalDate()
        db.rawQuery("SELECT day,zone,cutoff FROM memory_day_summary WHERE day BETWEEN ? AND ? AND cutoff<=?",
            arrayOf(earliest.toString(), latest.toString(), now.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val day = MemoryDay(LocalDate.parse(cursor.getString(0)), ZoneId.of(cursor.getString(1)))
                val cutoff = cursor.getLong(2)
                if (rows.any { day.contains(it.startedAt) && it.endedAt <= cutoff }) windows[day] = cutoff
            }
        }
        var changed = false
        for ((day, cutoff) in windows) if (request(db, day, cutoff, selfSpeechChanged)) changed = true
        return changed
    }

    suspend fun pendingCutoff(context: Context): Long? = SessionStore.locked(context) { db ->
        db.rawQuery("SELECT MAX(cutoff) FROM memory_day_summary WHERE state='pending'", null).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
    }
    suspend fun enqueueNightly(context: Context, day: MemoryDay, cutoff: Long) = SessionStore.locked(context) { db ->
        if (db.inTransaction { request(this, day, cutoff) }) changes.update { it + 1 }
    }

    suspend fun enqueueMissedDays(context: Context, zone: ZoneId, now: Long) = SessionStore.locked(context) { db ->
        val today = MemoryDay(Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), zone)
        val lastDue = if (today.summaryCutoff <= now) today else today.copy(date = today.date.minusDays(1))
        val through = lastDue.end
        val changed = db.inTransaction {
            val known = rawQuery("SELECT day FROM memory_day_summary WHERE zone=?", arrayOf(zone.id)).use { rows ->
                buildSet { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            var queued = false
            var from = 0L
            while (from < through) {
                // Jump between days with data using the transcript time index, not a scan of every transcript.
                val first = rawQuery("SELECT started_at FROM ambient_memory WHERE started_at>=? AND started_at<? ORDER BY started_at LIMIT 1",
                    arrayOf(from.toString(), through.toString())).use { if (it.moveToFirst()) it.getLong(0) else null } ?: break
                val day = MemoryDay(Instant.ofEpochMilli(first).atZone(zone).toLocalDate(), zone)
                if (day.date.toString() !in known && request(this, day, day.summaryCutoff)) queued = true
                from = day.end
            }
            queued
        }
        if (changed) changes.update { it + 1 }
    }

    suspend fun next(context: Context, scheduledCutoff: Long): DailyMemoryBatch? = SessionStore.locked(context) { db ->
        db.rawQuery("SELECT day,zone,cutoff,max_rowid,revision,cursor_at,cursor_id,draft,queue_id FROM memory_day_summary WHERE queue_id<=? AND cutoff<=? AND state='pending' ORDER BY queue_id,day,zone LIMIT 1",arrayOf(scheduledCutoff.toString(),scheduledCutoff.toString())).use { c ->
            if(!c.moveToFirst()) return@locked null
            val day=MemoryDay(LocalDate.parse(c.getString(0)),ZoneId.of(c.getString(1)))
            val cutoff=c.getLong(2); val maxRowId=c.getLong(3); val at=c.getLong(5); val id=c.getString(6)
            val candidates=db.rawQuery("""SELECT id FROM ambient_memory WHERE started_at>=? AND started_at<? AND ended_at<=? AND rowid<=?
                AND (started_at>? OR (started_at=? AND id>?)) ORDER BY started_at,id LIMIT ?""",
                arrayOf(day.start.toString(),day.end.toString(),cutoff.toString(),maxRowId.toString(),at.toString(),at.toString(),id,(SUMMARY_BATCH_MAX_ROWS + 1).toString())).use { rows ->
                buildList { while(rows.moveToNext()) add(checkNotNull(MemoryStore.read(db,rows.getString(0)))) }
            }
            check(candidates.isNotEmpty())
            val selected=mutableListOf<MemorySegment>()
            var characters=0
            for(row in candidates.take(SUMMARY_BATCH_MAX_ROWS)) {
                if(selected.isNotEmpty() && characters + row.text.length > SUMMARY_BATCH_MAX_CHARACTERS) break
                selected+=row; characters+=row.text.length
            }
            DailyMemoryBatch(day,c.getLong(8),cutoff,maxRowId,c.getInt(4),at,id,
                if(c.isNull(7)) null else JSONObject(c.getString(7)),selected,selected.size==candidates.size)
        }
    }

    suspend fun commit(context: Context, batch: DailyMemoryBatch, result: JSONObject, onCommitted: android.database.sqlite.SQLiteDatabase.() -> Unit = {}) = SessionStore.locked(context) { db -> db.inTransaction {
        rawQuery("SELECT revision,cursor_at,cursor_id,state FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(batch.day.date.toString(),batch.day.zone.id)).use {
            if (!it.moveToFirst() || it.getInt(0) != batch.revision) throw DailySnapshotChangedException()
            check(it.getLong(1)==batch.cursorAt && it.getString(2)==batch.cursorId && it.getString(3)=="pending")
        }
        com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch,result)
        val highlights=result.getJSONArray("highlights")
        for(i in 0 until highlights.length()) {
            val highlight=highlights.getJSONObject(i)
            val ids=highlight.getJSONArray("sources")
            val evidence=(0 until ids.length()).map { j ->
                val id=ids.getString(j)
                rawQuery("SELECT rowid FROM ambient_memory WHERE id=? AND rowid<=?",arrayOf(id,batch.maxRowId.toString())).use { check(it.moveToFirst()) }
                checkNotNull(MemoryStore.read(this,id)).also { check(batch.day.contains(it.startedAt) && it.endedAt<=batch.cutoff) }
            }
            highlight.put("started_at",evidence.minOf { it.startedAt }).put("ended_at",evidence.maxOf { it.endedAt })
        }
        result.put("highlights",org.json.JSONArray((0 until highlights.length()).map { highlights.getJSONObject(it) }.sortedBy { it.getLong("started_at") }))
        result.put("covered_until",batch.cutoff)
        val last=batch.rows.last()
        execSQL("""UPDATE memory_day_summary SET cursor_at=?,cursor_id=?,draft=?,result=CASE WHEN ? THEN ? ELSE result END,
            state=?,error='' WHERE day=? AND zone=? AND revision=?""",
            arrayOf(last.startedAt,last.id,result.toString(),batch.last,result.toString(),if(batch.last) "ready" else "pending",batch.day.date.toString(),batch.day.zone.id,batch.revision))
        onCommitted()
    }.also { changes.update { it + 1 } } }

    suspend fun failed(context: Context, batch: DailyMemoryBatch, message: String) = SessionStore.locked(context) { db ->
        db.execSQL("UPDATE memory_day_summary SET error=? WHERE day=? AND zone=? AND revision=? AND state='pending'",
            arrayOf(message.take(500),batch.day.date.toString(),batch.day.zone.id,batch.revision))
        changes.update { it + 1 }
    }
}
