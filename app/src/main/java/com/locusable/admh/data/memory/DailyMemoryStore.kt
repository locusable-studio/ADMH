package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.domain.memory.DailyMemorySummary
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_ROWS
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_CHARACTERS
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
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

internal object DailyMemoryStore {
    val changes = MutableStateFlow(0L)
    suspend fun read(context: Context, day: MemoryDay): DailyMemorySummary? = SessionStore.read(context) { db ->
        db.rawQuery("SELECT cutoff,state,result,error FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(day.date.toString(),day.zone.id)).use {
            if (it.moveToFirst()) DailyMemorySummary(day,it.getLong(0),it.getString(1)=="pending",
                if(it.isNull(2)) null else JSONObject(it.getString(2)),it.getString(3)) else null
        }
    }

    private fun request(db: SQLiteDatabase, day: MemoryDay, cutoff: Long): Boolean {
        require(cutoff >= day.start)
        var revision=0
        var count=-1L
        var maxRow=-1L
        var state = ""
        db.rawQuery("SELECT revision,source_count,max_rowid,state,cutoff FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(day.date.toString(),day.zone.id)).use {
            if(it.moveToFirst()) {
                state = it.getString(3)
                if (it.getLong(4) == cutoff) return false
                revision=it.getInt(0); count=it.getLong(1); maxRow=it.getLong(2)
            }
        }
        val snapshot=db.rawQuery("SELECT COUNT(*),COALESCE(MAX(rowid),0) FROM ambient_memory WHERE started_at>=? AND started_at<? AND ended_at<=?",
            arrayOf(day.start.toString(),day.end.toString(),cutoff.toString())).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        if(snapshot.first==0L || (state == "ready" && snapshot.first==count && snapshot.second==maxRow)) return false
        db.execSQL("""INSERT INTO memory_day_summary(day,zone,queue_id,cutoff,source_count,max_rowid,revision,state)
            VALUES (?,?,?,?,?,?,?,'pending') ON CONFLICT(day,zone) DO UPDATE SET queue_id=excluded.queue_id,
            cutoff=excluded.cutoff,source_count=excluded.source_count,max_rowid=excluded.max_rowid,
            revision=excluded.revision,state='pending',cursor_at=-1,cursor_id='',draft=NULL,error=''
        """.trimIndent(),arrayOf(day.date.toString(),day.zone.id,cutoff,cutoff,snapshot.first,snapshot.second,revision+1))
        return true
    }

    suspend fun pendingCutoff(context: Context): Long? = SessionStore.locked(context) { db ->
        db.rawQuery("SELECT MAX(cutoff) FROM memory_day_summary WHERE state='pending'", null).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }
    }
    suspend fun enqueueNightly(context: Context, day: MemoryDay, cutoff: Long) = SessionStore.locked(context) { db ->
        if (db.inTransaction { request(this, day, cutoff) }) changes.value++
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
            check(it.moveToFirst() && it.getInt(0)==batch.revision && it.getLong(1)==batch.cursorAt && it.getString(2)==batch.cursorId && it.getString(3)=="pending")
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
    }.also { changes.value++ } }

    suspend fun failed(context: Context, batch: DailyMemoryBatch, message: String) = SessionStore.locked(context) { db ->
        db.execSQL("UPDATE memory_day_summary SET error=? WHERE day=? AND zone=? AND revision=? AND state='pending'",
            arrayOf(message.take(500),batch.day.date.toString(),batch.day.zone.id,batch.revision))
        changes.value++
    }
}
