package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.memory.TopicPartitionSkill
import com.locusable.admh.application.memory.parseTopicReview
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.memory.TopicChanges
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicPartition
import com.locusable.admh.domain.memory.TopicReview
import com.locusable.admh.domain.memory.TopicText
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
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

    @Test fun isolatedQuestionAndAnswerStayInMemoryExtraction() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "topic-review-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val question = row.copy(id = "question", text = "备用钥匙放哪儿？")
        val answer = row.copy(id = "answer", startedAt = 2000, endedAt = 3000, text = "在书桌左边的抽屉里。")
        val rows = listOf(question, answer)
        try {
            rows.forEach { MemoryStore.save(context, it) }
            val batch = TopicBatch(rows, previous = null, context = emptyList(), endsAtSilence = true)
            val result = propose(batch, "1", "2")
            assertTrue(result.topics.isEmpty())
            MemoryTopics.commit(context, batch, result.topics, result.pendingFrom)
            SessionStore.locked(context) { db ->
                db.rawQuery("SELECT COUNT(*) FROM memory_topic", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
                assertEquals(rows.map { it.text }, rows.map { MemoryStore.read(db, it.id)?.text })
            }
            assertNull(MemoryTopics.next(context, 10_000))
            assertEquals(rows.map { it.id }, MemoryStore.nextBatch(context, 10_000)?.ids)
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun multipleTurnsInsideOneSourceCanStillFormATopic() = runBlocking {
        val discussion = row.copy(text = "方案何时上线？周五上线。周五没法验证，能提前吗？那周四先做一轮测试。")
        val result = propose(TopicBatch(listOf(discussion), previous = null, context = emptyList()), "1")
        assertEquals(listOf(discussion.id), result.topics.single().sources)
    }

    @Test fun singleReplyCanContinueAnEstablishedTopic() = runBlocking {
        val previous = topic.copy(closed = false)
        val reply = row.copy(id = "reply", startedAt = 2000, endedAt = 3000, text = "我来负责回归测试。")
        val earlier = row.copy(text = "定在周五发布。测试环境已经准备好，谁来负责回归？")
        val result = propose(TopicBatch(listOf(reply), previous, listOf(earlier)), "1", continues = true)
        assertTrue(result.topics.single().continues)
        assertEquals(listOf(reply.id), result.topics.single().sources)
    }

    @Test fun finalReviewCannotKeepAnIsolatedQuestionAndAnswer() {
        val exchange = row.copy(text = "几点关门？六点关门。")
        val keep = result("keep", "六点关门", "关门时间", "店里六点关门。")
        assertEquals(TopicReview.Dissolve, parseTopicReview(batch().copy(rows = listOf(exchange)), keep))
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

    private suspend fun propose(batch: TopicBatch, vararg sources: String, continues: Boolean = false): TopicPartition {
        val payload = JSONObject().put("pending_from", "").put("topics", JSONArray().put(JSONObject()
            .put("sources", JSONArray(sources.toList())).put("title", "候选主题").put("continues_previous", continues)))
        return TopicPartitionSkill.partition(batch, AiConfig(model = "replay-only"),
            execution = TaskExecution(commit = { _, _ -> })) { _, _, _ ->
            JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
                .put("type", "function_call").put("name", "partition_topics").put("call_id", "test-partition")
                .put("arguments", payload.toString()))).toString()
        }
    }
}
