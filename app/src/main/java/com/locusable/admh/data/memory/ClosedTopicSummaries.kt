package com.locusable.admh.data.memory

import android.content.Context
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.TopicText
import com.locusable.admh.domain.memory.topicSummarySource
import org.json.JSONObject

internal object ClosedTopicSummaries {
    private const val SOURCE_TOKEN_BUDGET = ContextTokens.CONTEXT_WINDOW -
        ContextTokens.DEFAULT_TASK_OUTPUT_TOKENS - ContextTokens.COMPACTION_HEADROOM

    suspend fun next(context: Context): ClosedTopicBatch? = SessionStore.locked(context) { db ->
        val topic = db.rawQuery("SELECT id FROM memory_topic WHERE closed=1 AND summary='' ORDER BY started_at,id LIMIT 1",null).use {
            if (it.moveToFirst()) checkNotNull(MemoryTopics.topic(db,it.getString(0))) else return@locked null
        }
        var at = -1L
        var id = ""
        val previous = db.rawQuery("SELECT cursor_at,cursor_id,title,summary FROM memory_topic_draft WHERE topic_id=?",arrayOf(topic.id)).use {
            if (it.moveToFirst()) {
                at = it.getLong(0); id = it.getString(1)
                TopicText(it.getString(2),it.getString(3))
            } else null
        }
        val candidates = db.rawQuery("""
            SELECT m.id FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
            WHERE s.topic_id=? AND (m.started_at>? OR (m.started_at=? AND m.id>?))
            ORDER BY m.started_at,m.id LIMIT ?
        """.trimIndent(), arrayOf(topic.id,at.toString(),at.toString(),id,if (previous == null) "-1" else "61")).use { c ->
            buildList {
                var tokens = 0L
                while (c.moveToNext()) {
                    val row = checkNotNull(MemoryStore.read(db,c.getString(0)))
                    add(row)
                    if (previous == null) {
                        tokens += ContextTokens.count(JSONObject.quote(row.topicSummarySource(topic.startedAt).toString())) + 1L
                        if (tokens > SOURCE_TOKEN_BUDGET) {
                            // Keep only enough rows to choose the fallback batch and detect continuation.
                            while (size < 61 && c.moveToNext()) {
                                add(checkNotNull(MemoryStore.read(db,c.getString(0))))
                            }
                            return@buildList
                        }
                    }
                }
                if (previous == null && isNotEmpty()) {
                    return@locked ClosedTopicBatch(topic, toList(), null, at, id, last = true)
                }
            }
        }
        check(candidates.isNotEmpty())
        val rows = mutableListOf<MemorySegment>()
        var tokens = 0
        for (row in candidates.take(60)) {
            val size = ContextTokens.count(JSONObject.quote(row.topicSummarySource(topic.startedAt).toString())) + 1
            if (rows.isNotEmpty() && tokens + size > SOURCE_TOKEN_BUDGET) break
            rows += row
            tokens += size
        }
        ClosedTopicBatch(topic,rows,previous,at,id,rows.size == candidates.size)
    }

    suspend fun commit(context: Context, batch: ClosedTopicBatch, text: TopicText, onCommitted: android.database.sqlite.SQLiteDatabase.() -> Unit = {}) = SessionStore.locked(context) { db ->
        text.validate()
        db.inTransaction {
            val current = MemoryTopics.topic(db, batch.topic.id)
            if (current == null || current.summary.isNotBlank() || current.revision != batch.topic.revision) {
                onCommitted()
                return@inTransaction
            }
            check(current.closed)
            rawQuery("SELECT cursor_at,cursor_id FROM memory_topic_draft WHERE topic_id=?",arrayOf(current.id)).use {
                if (it.moveToFirst()) check(it.getLong(0) == batch.cursorAt && it.getString(1) == batch.cursorId)
                else check(batch.cursorAt == -1L && batch.cursorId.isEmpty())
            }
            if (batch.last) {
                execSQL("UPDATE memory_topic SET title=CASE WHEN title='' THEN ? ELSE title END,summary=? WHERE id=? AND closed=1 AND revision=?",
                    arrayOf(text.title,text.summary,current.id,current.revision))
                execSQL("DELETE FROM memory_topic_draft WHERE topic_id=?",arrayOf(current.id))
            } else {
                val last = batch.rows.last()
                execSQL("INSERT INTO memory_topic_draft(topic_id,cursor_at,cursor_id,title,summary) VALUES (?,?,?,?,?) ON CONFLICT(topic_id) DO UPDATE SET cursor_at=excluded.cursor_at,cursor_id=excluded.cursor_id,title=excluded.title,summary=excluded.summary",
                    arrayOf(current.id,last.startedAt,last.id,text.title,text.summary))
            }
            onCommitted()
        }
        if (batch.last) MemoryTopics.changes.value++
    }
}
