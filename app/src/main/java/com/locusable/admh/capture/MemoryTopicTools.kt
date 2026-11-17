package com.locusable.admh.capture

import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.data.memory.MemoryTopics

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject

internal object MemoryTopicTools {
    private fun metadata(db: SQLiteDatabase, topic: MemoryTopic): JSONObject {
        val count = db.rawQuery("SELECT COUNT(*) FROM memory_topic_source WHERE topic_id=?", arrayOf(topic.id)).use {
            it.moveToFirst(); it.getLong(0)
        }
        return JSONObject().put("id", topic.id).put("title", if(topic.isOther) com.locusable.admh.appText(com.locusable.admh.R.string.memory_topic_other) else topic.title).put("is_other", topic.isOther).put("summary", topic.summary)
            .put("started_at", topic.startedAt).put("ended_at", topic.endedAt).put("revision", topic.revision)
            .put("state", if (topic.isOther) "other" else if (!topic.closed) "open" else if (topic.title.isBlank()) "pending_summary" else "summarized")
            .put("source_count", count)
    }

    fun search(db: SQLiteDatabase, query: String, after: Long, before: Long, offset: Int, limit: Int): JSONObject {
        require(query.length <= 300 && after >= 0 && before >= after && offset in 0..100_000 && limit in 1..20)
        val text = query.trim()
        val ids = if (before == after) emptyList() else db.rawQuery("""
            SELECT t.id FROM memory_topic t
            WHERE t.started_at<? AND t.ended_at>=?
              AND (?='' OR instr(lower(t.title),lower(?))>0 OR instr(lower(t.summary),lower(?))>0
                OR EXISTS (SELECT 1 FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
                  WHERE s.topic_id=t.id AND instr(lower(m.text),lower(?))>0))
            ORDER BY t.started_at DESC,t.id DESC LIMIT ? OFFSET ?
        """.trimIndent(), arrayOf(before.toString(), after.toString(), text, text, text, text,
            (limit + 1).toString(), offset.toString())).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return JSONObject().put("status", "ok")
            .put("topics", JSONArray(ids.take(limit).map { metadata(db, checkNotNull(MemoryTopics.topic(db, it))) }))
            .put("has_more", ids.size > limit).put("next_offset", offset + minOf(limit, ids.size))
    }

    fun read(db: SQLiteDatabase, id: String, offset: Int, limit: Int): JSONObject {
        require(offset in 0..100_000 && limit in 1..20)
        val topic = checkNotNull(MemoryTopics.topic(db, id)) { "主题组不存在" }
        val rows = db.rawQuery("""
            SELECT m.id FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
            WHERE s.topic_id=? ORDER BY m.started_at,m.rowid LIMIT ? OFFSET ?
        """.trimIndent(), arrayOf(id, (limit + 1).toString(), offset.toString())).use { c ->
            buildList { while (c.moveToNext()) add(checkNotNull(MemoryStore.read(db, c.getString(0)))) }
        }
        return metadata(db, topic).put("status", "ok")
            .put("memories", JSONArray(rows.take(limit).map { it.json(false) }))
            .put("has_more", rows.size > limit).put("next_offset", offset + minOf(limit, rows.size))
    }
}
