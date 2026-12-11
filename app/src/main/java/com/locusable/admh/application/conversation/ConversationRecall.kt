package com.locusable.admh.application.conversation

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.session.ConversationVectors
import com.locusable.admh.domain.query.QueryWindow
import org.json.JSONArray
import org.json.JSONObject

internal object ConversationRecall {
    private const val PAGE_SIZE = 8
    private const val EXCERPT_SIZE = 768
    private const val SOURCE_PAGE_SIZE = 24

    data class Source(val tool: String, val position: Long, val offset: Int = 0, val committed: Boolean = false) {
        fun json() = JSONObject().put("tool", tool).put("event_position", position).apply {
            if (offset > 0) put("character_offset", offset)
            if (committed) put("status", "committed")
        }
    }

    fun sourcePage(sources: List<Source>, offset: Int): JSONObject {
        require(offset in 0..sources.size)
        val page = sources.drop(offset).take(SOURCE_PAGE_SIZE)
        val next = offset + page.size
        return JSONObject().put("status", "ok").put("evidence_sources", JSONArray(page.map(Source::json)))
            .put("has_more", next < sources.size).put("next_evidence_offset", next)
    }

    private val eventTime = """COALESCE(json_extract(e.payload, '$.at'),
        (SELECT json_extract(u.payload, '$.at') FROM harness_event u
         WHERE u.session_id=e.session_id AND u.position<=e.position AND json_extract(u.payload, '$.role')='user'
         ORDER BY u.position DESC LIMIT 1), r.created_at)""".trimIndent()

    fun pageKey(args: JSONObject, range: QueryWindow): List<Any> {
        if (args.has("evidence_offset")) return listOf("evidence_sources", args.getInt("evidence_offset"))
        val position = args.optLong("event_position")
        return if (position > 0) listOf(position, args.optInt("character_offset"), args.optInt("limit", 6000))
        else listOf(position, args.optString("query").trim(), args.optInt("offset"), range.after, range.before)
    }

    fun query(db: SQLiteDatabase, session: String, args: JSONObject, range: QueryWindow, vector: FloatArray? = null,
        committedRun: String? = null): JSONObject {
        val position = args.optLong("event_position", 0)
        require(position >= 0)
        if (position > 0) {
            val offset = args.optInt("character_offset", 0)
            val limit = args.optInt("limit", 6000)
            require(limit in 1..6000)
            val source = db.rawQuery("""
                SELECT e.payload, $eventTime, e.session_id, e.run_id FROM harness_event e JOIN harness_run r ON r.id=e.run_id
                WHERE e.position=? AND (${ConversationVectors.VISIBLE} OR (json_extract(e.payload, '$.role') = 'tool'
                    AND json_extract(e.payload, '$.tool') <> 'recall_conversation'))
            """.trimIndent(), arrayOf(position.toString())).use {
                if (it.moveToFirst()) Triple(it.getString(0), it.getLong(1), session == it.getString(2) && committedRun == it.getString(3))
                else null
            } ?: return unavailableSource()
            val (payload, time, allowCommitted) = source
            val event = JSONObject(payload)
            if (event.optString("role") == "tool") {
                val tool = event.getString("tool")
                val result = JSONObject(event.getString("content"))
                val committed = allowCommitted && (ChatToolPolicy.isWrite(tool) || tool == "authorized_changes") &&
                    result.optString("status") == "committed"
                if (!committed && !ChatToolPolicy.recallableReceipt(tool, result)) return unavailableSource()
            }
            require(offset in 0..payload.length)
            val end = minOf(payload.length.toLong(), offset.toLong() + limit).toInt()
            return QueryWindow.annotate(JSONObject().put("status", "ok").put("event_position", position)
                .put("at", time).put("time_basis", if (event.has("at")) "event" else "turn_or_run")
                .put("content", payload.substring(offset, end)).put("next_offset", end).put("has_more", end < payload.length), range)
        }
        val offset = args.optInt("offset", 0)
        val query = args.optString("query")
        require(offset in 0..100_000 && query.length <= 300)
        if (query.isNotBlank()) return hybrid(db, query, offset, range, vector)
        val events = JSONArray()
        db.rawQuery("""
            SELECT e.position, e.session_id, e.payload, $eventTime AS event_at
            FROM harness_event e JOIN harness_run r ON r.id=e.run_id
            WHERE e.session_id=? AND ${ConversationVectors.VISIBLE} AND $eventTime>=CAST(? AS INTEGER) AND $eventTime<CAST(? AS INTEGER)
            ORDER BY e.position DESC LIMIT ${PAGE_SIZE + 1} OFFSET ?
        """.trimIndent(), arrayOf(session, range.after.toString(), range.before.toString(), offset.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val payload = cursor.getString(2)
                events.put(JSONObject().put("position", cursor.getLong(0)).put("session_id", cursor.getString(1))
                    .put("at", cursor.getLong(3)).put("time_basis", if (JSONObject(payload).has("at")) "event" else "turn_or_run")
                    .put("event", payload.take(EXCERPT_SIZE)).put("truncated", payload.length > EXCERPT_SIZE))
            }
        }
        val more = events.length() > PAGE_SIZE
        if (more) events.remove(PAGE_SIZE)
        return JSONObject().put("status", "ok").put("events", events).put("has_more", more).put("next_offset", offset + events.length())
    }
    private fun unavailableSource() = JSONObject().put("status", "error").put("reason", "not_a_recall_source")
        .put("message", "该位置不是可补读的原文。请使用检索命中的位置或已有的原文来源，不要读取检索回执本身。")

    private fun hybrid(db: SQLiteDatabase, query: String, offset: Int, range: QueryWindow, vector: FloatArray?): JSONObject {
        val terms = com.locusable.admh.data.memory.CardMemoryRepository.terms(query)
        val lexical = mutableListOf<Pair<Long, Double>>()
        val semantic = mutableListOf<Pair<Long, Double>>()
        db.rawQuery("""
            SELECT e.position,e.payload,v.embedding FROM harness_event e JOIN harness_run r ON r.id=e.run_id
            LEFT JOIN conversation_vector v ON v.event_position=e.position AND v.version=?
            WHERE ${ConversationVectors.VISIBLE} AND $eventTime>=CAST(? AS INTEGER) AND $eventTime<CAST(? AS INTEGER)
            ORDER BY e.position DESC
        """.trimIndent(), arrayOf(com.locusable.admh.data.session.ConversationVectors.VERSION,
            range.after.toString(),range.before.toString())).use { cursor ->
            while (cursor.moveToNext()) {
                val position = cursor.getLong(0)
                val payload = cursor.getString(1)
                val text = JSONObject(payload).optString("content").ifBlank { payload }
                val hits = terms.count { text.contains(it, ignoreCase = true) }
                val exact = text.contains(query.trim(), ignoreCase = true)
                if (exact || hits > 0) lexical += position to (hits + if (exact) 1000.0 else 0.0)
                if (vector != null && !cursor.isNull(2)) {
                    val bytes = cursor.getBlob(2)
                    if (bytes.size == vector.size * 4) {
                        val buffer = java.nio.ByteBuffer.wrap(bytes)
                        val score = com.locusable.admh.data.memory.CardMemoryRepository.cosine(vector, FloatArray(vector.size) { buffer.float })
                        if (score > 0) semantic += position to score
                    }
                }
            }
        }
        val selected = rankConversationMatches(lexical, semantic).drop(offset).take(PAGE_SIZE + 1)
        val events = JSONArray()
        for (position in selected.take(PAGE_SIZE)) {
            db.rawQuery("SELECT e.payload,e.session_id,$eventTime FROM harness_event e JOIN harness_run r ON r.id=e.run_id WHERE e.position=?",
                arrayOf(position.toString())).use { cursor ->
                if (cursor.moveToFirst()) {
                    val payload = cursor.getString(0)
                    events.put(JSONObject().put("position",position).put("session_id",cursor.getString(1))
                        .put("at",cursor.getLong(2)).put("time_basis",if(JSONObject(payload).has("at")) "event" else "turn_or_run")
                        .put("event",payload.take(EXCERPT_SIZE)).put("truncated",payload.length > EXCERPT_SIZE))
                }
            }
        }
        return QueryWindow.annotate(JSONObject().put("status","ok").put("events",events)
            .put("has_more",selected.size > PAGE_SIZE).put("next_offset",offset + events.length()),range)
    }

}

internal fun rankConversationMatches(lexical: List<Pair<Long, Double>>, semantic: List<Pair<Long, Double>>): List<Long> {
    val scores = mutableMapOf<Long, Double>()
    for (ranking in listOf(lexical, semantic)) {
        ranking.sortedWith(compareByDescending<Pair<Long, Double>> { it.second }.thenByDescending { it.first })
            .distinctBy { it.first }.forEachIndexed { index, (id, _) ->
                scores[id] = (scores[id] ?: 0.0) + 1.0 / (61 + index)
            }
    }
    return scores.entries.sortedWith(compareByDescending<Map.Entry<Long, Double>> { it.value }.thenByDescending { it.key }).map { it.key }
}
