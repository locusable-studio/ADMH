package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.MemoryStore

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.memory.MemorySegment
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryContextTools {
    fun overview(db: SQLiteDatabase, after: Long, before: Long, offset: Int, zone: String): JSONObject {
        require(after >= 0 && before >= after && offset in 0..100_000)
        val timezone = ZoneId.of(zone)
        val days = linkedMapOf<String, JSONObject>()
        var total = 0L
        var first: Long? = null
        var last: Long? = null
        db.rawQuery("SELECT started_at FROM ambient_memory WHERE started_at>=? AND started_at<? ORDER BY started_at,id",
            arrayOf(after.toString(), before.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val time = cursor.getLong(0)
                val date = Instant.ofEpochMilli(time).atZone(timezone).toLocalDate().toString()
                val day = days.getOrPut(date) { JSONObject().put("date", date).put("count", 0).put("first_at", time) }
                day.put("count", day.getInt("count") + 1).put("last_at", time)
                if (first == null) first = time
                last = time
                total++
            }
        }
        val page = days.values.drop(offset).take(10)
        val nextOffset = offset + page.size
        return JSONObject().put("speakers", JSONArray(db.rawQuery("SELECT id,name,is_self FROM speaker_profile WHERE id=? AND model_version=?", arrayOf(com.locusable.admh.speaker.SpeakerStore.SELF_ID, com.locusable.admh.speaker.SpeakerModelStore.VERSION)).use { c -> buildList { while (c.moveToNext()) add(JSONObject().put("id",c.getString(0)).put("name",c.getString(1)).put("is_self",c.getInt(2)==1)) } })).put("status", "ok").put("timezone", zone).put("count", total)
            .put("first_at", first ?: JSONObject.NULL).put("last_at", last ?: JSONObject.NULL)
            .put("days", JSONArray(page))
            .put("has_more", nextOffset < days.size).put("next_offset", nextOffset)
            .put("coverage_note", "These are saved transcript counts and first/last timestamps, not proof of continuous recording.")
    }

    fun around(db: SQLiteDatabase, id: String, before: Int, after: Int): JSONObject {
        require(before in 0..99 && after in 0..99 && before + after <= 99)
        val center = checkNotNull(MemoryStore.read(db, id)) { "记忆片段不存在" }
        fun neighbors(previous: Boolean, limit: Int): List<MemorySegment> {
            val comparison = if (previous) "<" else ">"
            val order = if (previous) "DESC" else "ASC"
            return db.rawQuery("SELECT id FROM ambient_memory WHERE session_id=? AND (started_at $comparison ? OR (started_at=? AND id $comparison ?)) ORDER BY started_at $order,id $order LIMIT ?",
                arrayOf(center.sessionId, center.startedAt.toString(), center.startedAt.toString(), id, limit.toString())).use { cursor ->
                buildList { while (cursor.moveToNext()) MemoryStore.read(db, cursor.getString(0))?.let(::add) }
            }
        }
        val older = neighbors(true, before + 1)
        val newer = neighbors(false, after + 1)
        return JSONObject().put("status", "ok").put("anchor_id", id)
            .put("memories", JSONArray((older.take(before).reversed() + center + newer.take(after)).map { it.json(false) }))
            .put("has_older", older.size > before).put("has_newer", newer.size > after)
    }
}
