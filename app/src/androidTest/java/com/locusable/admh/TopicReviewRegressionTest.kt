package com.locusable.admh

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.memory.parseTopicReview
import com.locusable.admh.data.memory.TopicChanges
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TopicReview
import com.locusable.admh.domain.memory.TopicText
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TopicReviewRegressionTest {
    private val topic = MemoryTopic("topic", "", "", 1000, 2000, 1, closed = true)
    private val row = MemorySegment("source", "session", 1000, 2000, "上午用一下探索环境，可能就要上线了。")

    private fun batch(last: Boolean = true, previous: TopicText? = null) =
        ClosedTopicBatch(topic, listOf(row), previous, -1, "", last)

    private fun result(action: String, evidence: String, title: String = "", summary: String = "") =
        JSONObject().put("action", action).put("title", title).put("summary", summary).put("evidence", evidence)

    @Test fun finalReviewRequiresEvidenceFromActualInput() {
        val isolated = result("dissolve", "用一下探索环境")
        assertEquals(TopicReview.Dissolve, parseTopicReview(batch(), isolated))
        assertTrue(runCatching { parseTopicReview(batch(), result("dissolve", "不存在的原文")) }.isFailure)
        assertTrue(runCatching { parseTopicReview(batch(), result("dissolve", "")) }.isFailure)
        val previous = TopicText("较早讨论", "双方讨论了预算，并比较了两个方案。")
        val keep = result("keep", "比较了两个方案", "预算讨论", "双方比较了预算方案。")
        assertEquals(TopicText("预算讨论", "双方比较了预算方案。"), parseTopicReview(batch(previous = previous), keep))
    }

    @Test fun intermediateBatchCannotDissolve() {
        val draft = result("draft", "", "累计纪要", "此前只有一条交代。")
        assertTrue(parseTopicReview(batch(last = false), draft) is TopicText)
        assertTrue(runCatching { parseTopicReview(batch(last = false), result("dissolve", row.text)) }.isFailure)
    }

    @Test fun dissolvingTopicKeepsTranscriptAndMarksItStandalone() {
        val db = SQLiteDatabase.create(null)
        try {
            db.setForeignKeyConstraintsEnabled(true)
            db.execSQL("CREATE TABLE ambient_memory (id TEXT PRIMARY KEY, text TEXT NOT NULL)")
            db.execSQL("CREATE TABLE memory_topic (id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE memory_topic_source (memory_id TEXT PRIMARY KEY REFERENCES ambient_memory(id) ON DELETE CASCADE, topic_id TEXT NOT NULL REFERENCES memory_topic(id) ON DELETE CASCADE)")
            db.execSQL("CREATE TABLE memory_topic_standalone (memory_id TEXT PRIMARY KEY REFERENCES ambient_memory(id) ON DELETE CASCADE, dissolve_token TEXT)")
            db.execSQL("INSERT INTO ambient_memory VALUES (?, ?)", arrayOf(row.id, row.text))
            db.execSQL("INSERT INTO memory_topic VALUES (?)", arrayOf(topic.id))
            db.execSQL("INSERT INTO memory_topic_source VALUES (?, ?)", arrayOf(row.id, topic.id))
            TopicChanges.dissolve(db, topic.id)
            db.rawQuery("SELECT text FROM ambient_memory WHERE id=?", arrayOf(row.id)).use {
                assertTrue(it.moveToFirst()); assertEquals(row.text, it.getString(0))
            }
            db.rawQuery("SELECT memory_id FROM memory_topic_standalone WHERE memory_id=?", arrayOf(row.id)).use {
                assertTrue(it.moveToFirst())
            }
            db.rawQuery("SELECT count(*) FROM memory_topic_source", null).use {
                assertTrue(it.moveToFirst()); assertEquals(0, it.getInt(0))
            }
        } finally { db.close() }
    }
}
