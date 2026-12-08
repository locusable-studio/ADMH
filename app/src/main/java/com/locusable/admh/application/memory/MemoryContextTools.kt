package com.locusable.admh.application.memory

import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.memory.CardMemoryRepository

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.query.QueryWindow
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryContextTools {
    const val SEARCH_TOKEN_LIMIT = 1_800
    const val SEARCH_LIMIT = 10
    private const val SEARCH_EXCERPT_CHARS = 160
    const val MAX_QUERY_INDEX = 2048

    fun searchCandidates(rows: List<MemorySegment>, query: String, range: QueryWindow): JSONObject {
        val terms = if (query.isBlank()) emptyList() else listOf(query) + CardMemoryRepository.terms(query).sortedByDescending(String::length)
        val matches = JSONArray()
        val page = JSONObject().put("status", "ok").put("query_range", range.json()).put("memories", matches)
        fun result() = page.put("more_matches", matches.length() < rows.size)

        for (row in rows.take(SEARCH_LIMIT)) {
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
            if (ContextTokens.count(JSONObject().put("output", result().toString()).toString()) > SEARCH_TOKEN_LIMIT) {
                matches.remove(matches.length() - 1)
                check(matches.length() > 0) { "单条原文搜索结果超过输出预算" }
                break
            }
        }
        return result()
    }

    /** Count and select visible original entries without retaining the entire requested history. */
    suspend fun ordinal(context: android.content.Context, range: QueryWindow, position: Int,
        order: String, query: String, speaker: String, sourceOffset: Int = 0,
        sourceAnchor: String = "", pageSize: Int = 1, queryAnchor: String = ""): JSONObject {
        if (position !in 1..MAX_QUERY_INDEX || sourceOffset !in 0..MAX_QUERY_INDEX ||
            order !in setOf("asc", "desc") || query.length > 300 || pageSize !in 1..10 ||
            (sourceOffset > 0 && sourceAnchor.isBlank()) ||
            (pageSize > 1 && (sourceOffset != 0 || sourceAnchor.isNotBlank()))) {
            return JSONObject().put("status", "unsupported").put("reason", "unsupported_query_parameters")
                .put("query_range", range.json())
        }
        val mergeTurns = com.locusable.admh.data.settings.SpeakerRecognitionPreferences.enabledSince(context) >= 0
        val job = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]
        val (count, ordered, fingerprint) = com.locusable.admh.data.session.SessionStore.readSnapshot(context) { db ->
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            fun digestValue(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                digest.update(bytes)
            }
            digestValue(JSONArray().put(range.json()).put(order).put(query).put(speaker).put(mergeTurns).toString())
            val zone = ZoneId.of(range.zone)
            val retained = java.util.ArrayDeque<com.locusable.admh.domain.memory.MemoryTimelineEntry>()
            val retainLimit = minOf(MAX_QUERY_INDEX, position + pageSize - 1)
            var count = 0
            val dayRows = mutableListOf<MemorySegment>()
            var currentDay: java.time.LocalDate? = null
            fun flushDay() {
                if (dayRows.isEmpty()) return
                val timeline = dayRows.map { row -> com.locusable.admh.domain.memory.MemoryTimelineEntry(
                    "raw-" + row.id, row.startedAt, memory = row,
                    hiddenByShortFilter = com.locusable.admh.domain.memory.isSingleCharacterMemory(row.text)) }
                val entries = com.locusable.admh.domain.memory.visibleOriginalEntries(timeline,
                    com.locusable.admh.data.settings.HIDE_SHORT_MEMORIES, mergeTurns)
                for (entry in entries) {
                    val parts = entry.transcriptParts
                    if (query.isNotBlank() && parts.none { it.text.contains(query, ignoreCase = true) }) continue
                    if (speaker.isNotBlank() && parts.none { row ->
                        row.speakerName != null && (speaker == "self" || speaker == row.speaker.id || speaker == row.speakerName)
                    }) continue
                    digestValue(JSONArray(parts.map { it.json() }).toString())
                    count++
                    if (order == "desc") {
                        if (retained.size < retainLimit) retained.addLast(entry)
                    } else {
                        retained.addLast(entry)
                        if (retained.size > retainLimit) retained.removeFirst()
                    }
                }
                dayRows.clear()
            }
            var before = Long.MAX_VALUE
            var beforeId = "\uffff"
            do {
                job?.let { if (!it.isActive) throw kotlinx.coroutines.CancellationException("Original query cancelled") }
                val page = com.locusable.admh.data.memory.MemoryStore.timelineOriginals(db, range.after, range.before, before, beforeId, "")
                for (row in page) {
                    val day = Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDate()
                    if (currentDay != null && currentDay != day) flushDay()
                    currentDay = day
                    dayRows.add(row)
                }
                page.lastOrNull()?.let { before = it.startedAt; beforeId = it.id }
            } while (page.size == 50)
            flushDay()
            val entries = retained.toList().let { if (order == "asc") it.asReversed() else it }
            Triple(count, entries.drop(position - 1).take(minOf(pageSize, MAX_QUERY_INDEX - position + 1)), digest.digest().joinToString("") { "%02x".format(it) })
        }
        val result = JSONObject().put("status", "ok").put("query_range", range.json())
            .put("order", order).put("position", position).put("count", count)
        result.put("query_anchor", fingerprint)
        if (queryAnchor.isNotBlank() && queryAnchor != fingerprint) {
            return result.put("status", "changed").put("reason", "original_query_changed")
        }
        fun anchor(parts: List<MemorySegment>): String {
            val bytes = JSONArray(parts.map { it.json() }).toString().toByteArray(Charsets.UTF_8)
            return java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        }
        fun hit(entry: com.locusable.admh.domain.memory.MemoryTimelineEntry, offset: Int, listing: Boolean): JSONObject {
            val parts = entry.transcriptParts
            val subset = parts.drop(offset).take(if (listing) 1 else 20)
            val text = subset.joinToString("\n\n") { it.text }
            val excerptEnd = minOf(if (listing) 160 else 600, text.length).let { end ->
                if (end < text.length && end > 0 && text[end - 1].isHighSurrogate()) end - 1 else end
            }
            val shown = subset.size
            return JSONObject().put("started_at", parts.minOf { it.startedAt })
                .put("ended_at", parts.maxOf { it.endedAt })
                .put("text", text.substring(0, excerptEnd)).put("truncated", excerptEnd < text.length || offset + shown < parts.size)
                .put("source_ids", JSONArray(subset.map { it.id }))
                .put("source_offset", offset).put("source_count", parts.size)
                .put("source_anchor", anchor(parts))
                .put("next_source_offset", if (offset + shown < parts.size && offset + shown <= MAX_QUERY_INDEX) offset + shown else JSONObject.NULL)
                .put("source_pagination_limited", offset + shown < parts.size && offset + shown > MAX_QUERY_INDEX)
                .put("speaker", parts.first().speaker.json().put("name", parts.first().speakerName ?: JSONObject.NULL)
                    .put("is_self", parts.first().speakerIsSelf))
                .also { QueryWindow.annotate(it, range).remove("query_range") }
        }
        if (pageSize > 1) {
            result.put("memories", JSONArray(ordered.map { hit(it, 0, true) }))
            val next = position.toLong() + ordered.size
            return result.put("next_position", if (next <= count && next <= MAX_QUERY_INDEX && ordered.isNotEmpty()) next else JSONObject.NULL)
                .put("pagination_limited", next <= count && next > MAX_QUERY_INDEX && ordered.isNotEmpty())
        }
        val selected = ordered.firstOrNull()
        if (sourceAnchor.isNotBlank() && (selected == null || anchor(selected.transcriptParts) != sourceAnchor)) {
            return result.put("status", "changed").put("reason", "original_selection_changed")
        }
        return result.put("memory", selected?.let { hit(it, sourceOffset, false) } ?: JSONObject.NULL)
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
}
