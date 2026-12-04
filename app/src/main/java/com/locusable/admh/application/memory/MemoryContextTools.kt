package com.locusable.admh.application.memory

import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.memory.CardMemoryRepository
import com.locusable.admh.data.memory.MemoryStore

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.query.QueryWindow
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryContextTools {
    const val SEARCH_PAGE_TOKENS = 1_800
    private const val SEARCH_EXCERPT_CHARS = 160

    fun searchPage(rows: List<MemorySegment>, query: String, offset: Int, limit: Int, range: QueryWindow): JSONObject {
        val terms = if (query.isBlank()) emptyList() else listOf(query) + CardMemoryRepository.terms(query).sortedByDescending(String::length)
        val matches = JSONArray()
        val page = JSONObject().put("status", "ok").put("query_range", range.json()).put("memories", matches)
        fun pagination() = page.put("has_more", matches.length() < rows.size).put("next_offset", offset + matches.length())

        for (row in rows.take(limit)) {
            val text = row.text
            val center = terms.firstNotNullOfOrNull { term ->
                text.indexOf(term, ignoreCase = true).takeIf { it >= 0 }?.let { it + minOf(term.length, SEARCH_EXCERPT_CHARS) / 2 }
            } ?: 0
            var start = (center - SEARCH_EXCERPT_CHARS / 2).coerceIn(0, (text.length - SEARCH_EXCERPT_CHARS).coerceAtLeast(0))
            if (start > 0 && text[start].isLowSurrogate()) start++
            var end = minOf(start + SEARCH_EXCERPT_CHARS, text.length)
            if (end < text.length && text[end - 1].isHighSurrogate()) end--
            val hit = JSONObject().put("id", row.id).put("started_at", row.startedAt).put("ended_at", row.endedAt)
                .put("speaker", row.speaker.json().put("name", row.speakerName ?: JSONObject.NULL).put("is_self", row.speakerIsSelf))
                .put("text", text.substring(start, end)).put("excerpt_offset", start)
                .put("truncated", start > 0 || end < text.length)
            QueryWindow.annotate(hit, range).remove("query_range")
            matches.put(hit)
            if (ContextTokens.count(JSONObject().put("output", pagination().toString()).toString()) > SEARCH_PAGE_TOKENS) {
                matches.remove(matches.length() - 1)
                check(matches.length() > 0) { "单条原文搜索结果超过输出预算" }
                break
            }
        }
        return pagination()
    }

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
