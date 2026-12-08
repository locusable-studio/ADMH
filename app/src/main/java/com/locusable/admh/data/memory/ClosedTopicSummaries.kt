package com.locusable.admh.data.memory

import android.content.Context
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_ROWS
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_CHARACTERS
import com.locusable.admh.domain.memory.TopicEvidence
import com.locusable.admh.domain.memory.TopicReview
import com.locusable.admh.domain.memory.TopicText
import com.locusable.admh.domain.memory.topicSummarySource
import org.json.JSONArray
import org.json.JSONObject

internal object ClosedTopicSummaries {
    private const val SOURCE_TOKEN_BUDGET = ContextTokens.CONTEXT_WINDOW -
        ContextTokens.DEFAULT_TASK_OUTPUT_TOKENS - ContextTokens.COMPACTION_HEADROOM

    fun refreshAfterSelfRecognition(db: android.database.sqlite.SQLiteDatabase, sourceIds: List<String>): Boolean {
        val topics = buildSet {
            for (ids in sourceIds.chunked(500)) {
                val binds = ids.joinToString(",") { "?" }
                db.rawQuery("""SELECT DISTINCT t.id FROM memory_topic_source s JOIN memory_topic t ON t.id=s.topic_id
                    WHERE s.memory_id IN ($binds) AND t.closed=1
                    AND (t.summary='' OR t.summary_origin IN ('generated','refresh'))""", ids.toTypedArray()).use { rows ->
                    while (rows.moveToNext()) add(rows.getString(0))
                }
            }
        }
        for (id in topics) {
            db.execSQL("""UPDATE memory_topic SET revision=revision+1,
                summary_origin=CASE WHEN summary='' THEN '' ELSE 'refresh' END WHERE id=?""", arrayOf(id))
            db.execSQL("DELETE FROM memory_topic_draft WHERE topic_id=?", arrayOf(id))
        }
        return topics.isNotEmpty()
    }

    suspend fun next(context: Context): ClosedTopicBatch? = SessionStore.locked(context) { db ->
        val topic = db.rawQuery("SELECT id FROM memory_topic WHERE closed=1 AND (summary='' OR summary_origin='refresh') ORDER BY started_at,id LIMIT 1",null).use {
            if (it.moveToFirst()) checkNotNull(MemoryTopics.topic(db,it.getString(0))) else return@locked null
        }
        var at = -1L
        var id = ""
        val previous = db.rawQuery("SELECT cursor_at,cursor_id,title,summary,progress FROM memory_topic_draft WHERE topic_id=?",arrayOf(topic.id)).use {
            if (it.moveToFirst()) {
                at = it.getLong(0); id = it.getString(1)
                val progress = JSONArray(it.getString(4))
                TopicReview.Draft(TopicText(it.getString(2), it.getString(3)), List(progress.length()) { index ->
                    val anchor = progress.getJSONObject(index)
                    TopicEvidence(anchor.getString("source"), anchor.getString("quote"))
                })
            } else null
        }
        val candidates = db.rawQuery("""
            SELECT m.id FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
            WHERE s.topic_id=? AND (m.started_at>? OR (m.started_at=? AND m.id>?))
            ORDER BY m.started_at,m.id LIMIT ?
        """.trimIndent(), arrayOf(topic.id, at.toString(), at.toString(), id, (SUMMARY_BATCH_MAX_ROWS + 1).toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(checkNotNull(MemoryStore.read(db, cursor.getString(0))))
            }
        }
        check(candidates.isNotEmpty())
        val rows = mutableListOf<MemorySegment>()
        var tokens = 0
        var characters = 0
        for (row in candidates.take(SUMMARY_BATCH_MAX_ROWS)) {
            val size = ContextTokens.count(JSONObject.quote(row.topicSummarySource(topic.startedAt, "s${rows.size + 1}").toString())) + 1
            if (rows.isNotEmpty() && (tokens + size > SOURCE_TOKEN_BUDGET ||
                        characters + row.text.length > SUMMARY_BATCH_MAX_CHARACTERS)) break
            rows += row
            tokens += size
            characters += row.text.length
        }
        ClosedTopicBatch(topic, rows, previous?.text, at, id, rows.size == candidates.size, previous?.progress.orEmpty())
    }

    suspend fun commit(context: Context, batch: ClosedTopicBatch, review: TopicReview, onCommitted: android.database.sqlite.SQLiteDatabase.() -> Unit = {}) = SessionStore.locked(context) { db ->
        require(batch.last == (review !is TopicReview.Draft))
        db.inTransaction {
            val current = MemoryTopics.topic(db, batch.topic.id)
            if (current == null || current.summary != batch.topic.summary || current.revision != batch.topic.revision) {
                onCommitted()
                return@inTransaction
            }
            check(current.closed)
            rawQuery("SELECT cursor_at,cursor_id FROM memory_topic_draft WHERE topic_id=?",arrayOf(current.id)).use {
                if (it.moveToFirst()) check(it.getLong(0) == batch.cursorAt && it.getString(1) == batch.cursorId)
                else check(batch.cursorAt == -1L && batch.cursorId.isEmpty())
            }
            when (review) {
                TopicReview.Dissolve -> if (current.summary.isBlank()) TopicChanges.dissolve(this, current.id) else {
                    execSQL("UPDATE memory_topic SET summary_origin='generated' WHERE id=?", arrayOf(current.id))
                    execSQL("DELETE FROM memory_topic_draft WHERE topic_id=?", arrayOf(current.id))
                }
                is TopicText -> {
                    review.validate()
                    execSQL("UPDATE memory_topic SET title=CASE WHEN title='' THEN ? ELSE title END,summary=?,summary_origin='generated' WHERE id=? AND closed=1 AND revision=?",
                        arrayOf(review.title,review.summary,current.id,current.revision))
                    execSQL("DELETE FROM memory_topic_draft WHERE topic_id=?",arrayOf(current.id))
                }
                is TopicReview.Draft -> {
                    review.text.validate()
                    val last = batch.rows.last()
                    execSQL("""
                        INSERT INTO memory_topic_draft(topic_id,cursor_at,cursor_id,title,summary,progress) VALUES (?,?,?,?,?,?)
                        ON CONFLICT(topic_id) DO UPDATE SET cursor_at=excluded.cursor_at,cursor_id=excluded.cursor_id,
                            title=excluded.title,summary=excluded.summary,progress=excluded.progress
                    """.trimIndent(), arrayOf(current.id, last.startedAt, last.id, review.text.title, review.text.summary,
                        JSONArray(review.progress.map { it.json() }).toString()))
                }
            }
            onCommitted()
        }
        if (batch.last) MemoryTopics.changes.value++
    }
}
