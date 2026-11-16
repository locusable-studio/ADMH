package com.locusable.admh.capture

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.data.inTransaction
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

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

internal data class DailyMemorySummary(val day: MemoryDay, val cutoff: Long, val pending: Boolean, val result: JSONObject?, val error: String)
internal data class DailyMemoryBatch(val day: MemoryDay, val queueId: Long, val cutoff: Long, val maxRowId: Long,
    val revision: Int, val cursorAt: Long, val cursorId: String, val previous: JSONObject?, val rows: List<MemorySegment>, val last: Boolean)

internal object DailyMemoryStore {
    val changes = MutableStateFlow(0L)
    suspend fun read(context: Context, day: MemoryDay): DailyMemorySummary? = HarnessStore.locked(context) { db ->
        db.rawQuery("SELECT cutoff,state,result,error FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(day.date.toString(),day.zone.id)).use {
            if (it.moveToFirst()) DailyMemorySummary(day,it.getLong(0),it.getString(1)=="pending",
                if(it.isNull(2)) null else JSONObject(it.getString(2)),it.getString(3)) else null
        }
    }

    private fun request(db: SQLiteDatabase, day: MemoryDay, cutoff: Long, queueId: () -> Long): Boolean {
        require(cutoff >= day.end)
        var revision=0
        var count=-1L
        var maxRow=-1L
        db.rawQuery("SELECT revision,source_count,max_rowid,state FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(day.date.toString(),day.zone.id)).use {
            if(it.moveToFirst()) {
                if(it.getString(3)=="pending") return false
                revision=it.getInt(0); count=it.getLong(1); maxRow=it.getLong(2)
            }
        }
        val snapshot=db.rawQuery("SELECT COUNT(*),COALESCE(MAX(rowid),0) FROM ambient_memory WHERE started_at>=? AND started_at<? AND ended_at<=?",
            arrayOf(day.start.toString(),day.end.toString(),cutoff.toString())).use { it.moveToFirst(); it.getLong(0) to it.getLong(1) }
        if(snapshot.first==0L || (snapshot.first==count && snapshot.second==maxRow)) return false
        db.execSQL("""INSERT INTO memory_day_summary(day,zone,queue_id,cutoff,source_count,max_rowid,revision,state)
            VALUES (?,?,?,?,?,?,?,'pending') ON CONFLICT(day,zone) DO UPDATE SET queue_id=excluded.queue_id,
            cutoff=excluded.cutoff,source_count=excluded.source_count,max_rowid=excluded.max_rowid,
            revision=excluded.revision,state='pending',cursor_at=-1,cursor_id='',draft=NULL,error=''
        """.trimIndent(),arrayOf(day.date.toString(),day.zone.id,queueId(),cutoff,snapshot.first,snapshot.second,revision+1))
        return true
    }

    suspend fun enqueueCompletedDays(context: Context, job: MemoryProcessingJob) = HarnessStore.locked(context) { db ->
        val zone=ZoneId.systemDefault()
        val today=Instant.ofEpochMilli(job.cutoff).atZone(zone).toLocalDate()
        val bounds=db.rawQuery("SELECT MIN(started_at),MAX(started_at) FROM ambient_memory WHERE ended_at<=?",arrayOf(job.cutoff.toString())).use {
            it.moveToFirst()
            if(it.isNull(0)) return@locked
            Instant.ofEpochMilli(it.getLong(0)).atZone(zone).toLocalDate() to Instant.ofEpochMilli(it.getLong(1)).atZone(zone).toLocalDate()
        }
        var date=bounds.first
        val last=minOf(bounds.second,today.minusDays(1))
        var changed=false
        db.inTransaction {
            while(date<=last) {
                changed=request(this,MemoryDay(date,zone),job.cutoff,{job.id}) || changed
                date=date.plusDays(1)
            }
        }
        if(changed) changes.value++
    }

    suspend fun next(context: Context, job: MemoryProcessingJob): DailyMemoryBatch? = HarnessStore.locked(context) { db ->
        db.rawQuery("SELECT day,zone,cutoff,max_rowid,revision,cursor_at,cursor_id,draft FROM memory_day_summary WHERE queue_id=? AND state='pending' ORDER BY day,zone LIMIT 1",arrayOf(job.id.toString())).use { c ->
            if(!c.moveToFirst()) return@locked null
            val day=MemoryDay(LocalDate.parse(c.getString(0)),ZoneId.of(c.getString(1)))
            val cutoff=c.getLong(2); val maxRowId=c.getLong(3); val at=c.getLong(5); val id=c.getString(6)
            val candidates=db.rawQuery("""SELECT id FROM ambient_memory WHERE started_at>=? AND started_at<? AND ended_at<=? AND rowid<=?
                AND (started_at>? OR (started_at=? AND id>?)) ORDER BY started_at,id LIMIT 61""",
                arrayOf(day.start.toString(),day.end.toString(),cutoff.toString(),maxRowId.toString(),at.toString(),at.toString(),id)).use { rows ->
                buildList { while(rows.moveToNext()) add(checkNotNull(MemoryStore.read(db,rows.getString(0)))) }
            }
            check(candidates.isNotEmpty())
            val selected=mutableListOf<MemorySegment>()
            var characters=0
            for(row in candidates.take(60)) {
                if(selected.isNotEmpty() && characters+row.text.length>20_000) break
                selected+=row; characters+=row.text.length
            }
            DailyMemoryBatch(day,job.id,cutoff,maxRowId,c.getInt(4),at,id,
                if(c.isNull(7)) null else JSONObject(c.getString(7)),selected,selected.size==candidates.size)
        }
    }

    suspend fun commit(context: Context, batch: DailyMemoryBatch, result: JSONObject) = HarnessStore.locked(context) { db -> db.inTransaction {
        rawQuery("SELECT revision,cursor_at,cursor_id,state FROM memory_day_summary WHERE day=? AND zone=?",arrayOf(batch.day.date.toString(),batch.day.zone.id)).use {
            check(it.moveToFirst() && it.getInt(0)==batch.revision && it.getLong(1)==batch.cursorAt && it.getString(2)==batch.cursorId && it.getString(3)=="pending")
        }
        DailyMemorySummarizer.validate(batch,result)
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
        changes.value++
    } }

    suspend fun failed(context: Context, batch: DailyMemoryBatch, message: String) = HarnessStore.locked(context) { db ->
        db.execSQL("UPDATE memory_day_summary SET error=? WHERE day=? AND zone=? AND revision=? AND state='pending'",
            arrayOf(message.take(500),batch.day.date.toString(),batch.day.zone.id,batch.revision))
        changes.value++
    }
}
