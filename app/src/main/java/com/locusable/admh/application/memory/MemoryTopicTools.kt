package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.memory.TopicVectors

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.query.QueryWindow
import org.json.JSONArray
import org.json.JSONObject

internal data class TopicSearchPage(val query: String, val range: QueryWindow) {
    init { require(query.length <= 300) }

    fun reuseKey(db: SQLiteDatabase, inputCount: Int): String {
        val generation = db.rawQuery("SELECT generation FROM topic_search_generation", null).use {
            check(it.moveToFirst()); it.getLong(0)
        }
        return JSONArray(listOf(inputCount, generation, TopicVectors.VERSION, query, range.after, range.before)).toString()
    }
}

internal object MemoryTopicTools {
    internal fun metadata(db: SQLiteDatabase, topic: MemoryTopic): JSONObject {
        val count = db.rawQuery("SELECT COUNT(*) FROM memory_topic_source WHERE topic_id=?", arrayOf(topic.id)).use {
            it.moveToFirst(); it.getLong(0)
        }
        return JSONObject().put("id", topic.id).put("title", topic.displayTitle).put("summary", topic.summary)
            .put("started_at", topic.startedAt).put("ended_at", topic.endedAt).put("revision", topic.revision)
            .put("state", if (!topic.closed) "open" else if (topic.summary.isBlank()) "pending_summary" else "summarized")
            .put("source_count", count)
    }

    fun search(db: SQLiteDatabase, query: String, after: Long, before: Long, offset: Int, limit: Int, vector: FloatArray? = null): JSONObject {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..100)
        val text = query.trim()
        val hybrid = vector != null && text.isNotEmpty() && before > after
        val lexical = if (before == after) emptyList() else db.rawQuery("""
            SELECT t.id FROM memory_topic t
            WHERE t.started_at<? AND t.ended_at>=?
              AND (?='' OR instr(lower(t.title || ' ' || t.provisional_title),lower(?))>0 OR instr(lower(t.summary),lower(?))>0
                OR EXISTS (SELECT 1 FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
                  WHERE s.topic_id=t.id AND instr(lower(m.text),lower(?))>0))
            ORDER BY t.started_at DESC,t.id DESC LIMIT ? OFFSET ?
        """.trimIndent(), arrayOf(before.toString(), after.toString(), text, text, text, text,
            (if (hybrid) -1 else limit + 1).toString(), (if (hybrid) 0 else offset).toString())).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        val ids = if (hybrid) {
            val scores = linkedMapOf<String, Double>()
            for (ranking in listOf(lexical, TopicVectors.ranked(db, checkNotNull(vector), after, before))) {
                ranking.forEachIndexed { index, id -> scores[id] = (scores[id] ?: 0.0) + 1.0 / (61 + index) }
            }
            scores.entries.sortedByDescending { it.value }.drop(offset).take(limit + 1).map { it.key }
        } else lexical
        return JSONObject().put("status", "ok")
            .put("topics", JSONArray(ids.take(limit).map { metadata(db, checkNotNull(MemoryTopics.topic(db, it))) }))
            .put("has_more", ids.size > limit).put("next_offset", offset + minOf(limit, ids.size))
    }

    fun ordered(db: SQLiteDatabase, args: JSONObject, range: QueryWindow): JSONObject {
        val query = args.getString("query").trim()
        val ids = db.rawQuery("""
            SELECT t.id FROM memory_topic t WHERE t.started_at<? AND t.ended_at>=?
              AND EXISTS (SELECT 1 FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
                  WHERE s.topic_id=t.id AND m.started_at>=? AND m.started_at<?)
              AND (?='' OR instr(lower(t.title || ' ' || t.provisional_title || ' ' || t.summary),lower(?))>0
                  OR EXISTS (SELECT 1 FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
                      WHERE s.topic_id=t.id AND m.started_at>=? AND m.started_at<? AND instr(lower(m.text),lower(?))>0))
        """.trimIndent(), arrayOf(range.before.toString(), range.after.toString(), range.after.toString(), range.before.toString(),
            query, query, range.after.toString(), range.before.toString(), query)).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
        val topics = ids.mapNotNull { id ->
            val visible = db.rawQuery("""SELECT m.text FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
                WHERE s.topic_id=? AND m.started_at>=? AND m.started_at<?""", arrayOf(id, range.after.toString(), range.before.toString())).use { rows ->
                var hasContent = false
                var hasLong = false
                while (rows.moveToNext()) {
                    val text = rows.getString(0)
                    if (com.locusable.admh.domain.text.hasTranscriptContent(text)) hasContent = true
                    if (!com.locusable.admh.domain.memory.isSingleCharacterMemory(text)) hasLong = true
                }
                hasContent && (!com.locusable.admh.data.settings.HIDE_SHORT_MEMORIES || hasLong)
            }
            if (!visible) null else MemoryTopics.topic(db, id)?.let { topic ->
                metadata(db, topic).apply {
                    val summary = getString("summary")
                    val excerpt = com.locusable.admh.agent.ContextTokens.take(summary, 120)
                    if (excerpt != summary) put("summary", excerpt).put("summary_truncated", true)
                }
            }
        }
        return OrderedSearch.select(args, range, "topic", topics, "started_at")
    }

    private const val CHAT_SEARCH_LIMIT = 10

    fun candidates(db: SQLiteDatabase, page: TopicSearchPage, vector: FloatArray?): JSONObject =
        search(db, page.query, page.range.after, page.range.before, 0, CHAT_SEARCH_LIMIT, vector).apply {
            put("query", page.query).put("more_matches", remove("has_more"))
            remove("next_offset")
            val topics = getJSONArray("topics")
            for (index in 0 until topics.length()) {
                val topic = topics.getJSONObject(index)
                val summary = topic.getString("summary")
                val excerpt = com.locusable.admh.agent.ContextTokens.take(summary, 120)
                if (excerpt != summary) topic.put("summary", excerpt).put("summary_truncated", true)
            }
        }

    fun read(db: SQLiteDatabase, id: String): JSONObject =
        metadata(db, checkNotNull(MemoryTopics.topic(db, id)) { "主题组不存在" }).put("status", "ok")
}
