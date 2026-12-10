package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.memory.MemoryExtractionTool
import com.locusable.admh.application.memory.TopicPartitionSkill
import com.locusable.admh.application.memory.TopicSummarySkill
import com.locusable.admh.application.memory.parseTopicReview
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.memory.TopicChanges
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.AudioTags
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TOPIC_SILENCE_MILLIS
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicContinuation
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.domain.memory.TopicPartition
import com.locusable.admh.domain.memory.TopicReview
import com.locusable.admh.domain.memory.TopicText
import com.locusable.admh.speaker.SpeakerMatch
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

    private fun result(action: String, vararg excerpts: Pair<String, String>, title: String = "", summary: String = "") =
        JSONObject().put("action", action).put("title", title).put("summary", summary)
            .put("progress", JSONArray(excerpts.map { (source, quote) -> JSONObject().put("source", source).put("quote", quote) }))

    @Test fun topicSummaryRequestUsesFirstPersonOnlyForFullyMatchedSelf() = runBlocking {
        val self = row.copy(speaker = SpeakerMatch("self", "matched", selfCoverage = 1f), speakerName = "本人", speakerIsSelf = true,
            audioTags = AudioTags(null, "Speech"))
        val other = row.copy(id = "other", speaker = SpeakerMatch("other", "matched"), speakerName = "同事")
        val unidentified = self.copy(id = "unknown", speaker = SpeakerMatch(status = "unidentified"))
        val mixed = self.copy(id = "mixed", speaker = self.speaker.copy(selfCoverage = .4f))
        val unknownCoverage = self.copy(id = "unknown-coverage", speaker = self.speaker.copy(selfCoverage = null))
        assertTrue(mixed.isOwnSpeech())
        val result = TopicSummarySkill.summarize(batch().copy(rows = listOf(self, other, unidentified, mixed, unknownCoverage)),
            AiConfig(model = "replay-only"), execution = TaskExecution(commit = { _, _ -> })) { _, _, body ->
            assertTrue(body.getString("instructions").contains("用第一人称"))
            val content = body.getJSONArray("input").getJSONObject(0).getString("content")
            val sources = JSONObject(content).getJSONArray("sources")
            val source = sources.getJSONArray(0)
            assertEquals("本人", source.getString(2))
            assertEquals(row.text, source.getString(3))
            assertTrue(source.getBoolean(4))
            assertTrue(source.isNull(5))
            assertEquals("Speech", source.getString(6))
            assertEquals("同事", sources.getJSONArray(1).getString(2))
            assertFalse(sources.getJSONArray(1).getBoolean(4))
            for (index in 2..4) {
                assertTrue(sources.getJSONArray(index).isNull(2))
                assertFalse(sources.getJSONArray(index).getBoolean(4))
            }
            JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
                .put("type", "function_call").put("name", "summarize_topic").put("call_id", "test-summary")
                .put("arguments", result("dissolve").toString()))).toString()
        }
        assertEquals(TopicReview.Dissolve, result)
    }

    @Test fun collectionPreferencesChangeOnlyTheLastInputForBothTopicStages() = runBlocking {
        val config = AiConfig(model = "replay-only")
        val preference = "优先收录设备排障。"
        for (tool in listOf("partition_topics", "summarize_topic")) {
            lateinit var baseline: String
            for (value in listOf("", preference)) {
                val request: suspend (AiConfig, com.locusable.admh.ai.AiProfile, JSONObject) -> String = { _, _, body ->
                    val input = body.getJSONArray("input")
                    if (value.isEmpty()) {
                        baseline = body.toString()
                        assertFalse(input.toString().contains("collection_preferences"))
                    } else {
                        val tail = input.remove(input.length() - 1) as JSONObject
                        assertEquals(value, JSONObject(tail.getString("content")).getString("collection_preferences"))
                        assertEquals(baseline, body.toString())
                    }
                    val arguments = if (tool == "partition_topics") """{"pending_from":"","topics":[]}""" else result("dissolve").toString()
                    JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
                        .put("type", "function_call").put("name", tool).put("call_id", "test-preference")
                        .put("arguments", arguments))).toString()
                }
                if (tool == "partition_topics") {
                    TopicPartitionSkill.partition(TopicBatch(listOf(row)), config,
                        execution = TaskExecution(commit = { _, _ -> }), collectionPreferences = value, request = request)
                } else {
                    TopicSummarySkill.summarize(batch(), config,
                        execution = TaskExecution(commit = { _, _ -> }), collectionPreferences = value, request = request)
                }
            }
        }
    }

    @Test fun refreshingPublishedTopicDoesNotApplyCollectionPreferences() = runBlocking {
        val preference = "跳过例行进度同步。"
        val published = batch().copy(topic = topic.copy(summary = "既有摘要。"))
        val review = TopicSummarySkill.summarize(published, AiConfig(model = "replay-only"),
            execution = TaskExecution(commit = { _, _ -> }), collectionPreferences = preference) { _, _, body ->
            assertFalse(body.getJSONArray("input").toString().contains("collection_preferences"))
            JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
                .put("type", "function_call").put("name", "summarize_topic").put("call_id", "refresh-topic")
                .put("arguments", result("dissolve").toString()))).toString()
        }
        assertEquals(TopicReview.Dissolve, review)
    }

    @Test fun finalReviewRequiresOrderedNonOverlappingTranscriptExcerpts() {
        val exchange = row.copy(text = "手机壳会发光吗？我们一起到暗处试一下。试过了，这个不发光。")
        val closed = batch().copy(rows = listOf(exchange))
        val goal = "s1" to "手机壳会发光吗"
        val action = "s1" to "一起到暗处试一下"
        val outcome = "s1" to "这个不发光"
        val title = "测试手机壳"
        val summary = "一起到暗处测试手机壳，发现它不发光。"
        val expected = TopicText(title, summary)
        assertEquals(expected, parseTopicReview(closed, result("keep", goal, action, outcome, title = title, summary = summary)))
        assertTrue(runCatching { parseTopicReview(closed, result("keep", goal, outcome, action, title = title, summary = summary)) }.isFailure)
        assertTrue(runCatching { parseTopicReview(closed, result("keep", goal, "s1" to "发光吗", outcome, title = title, summary = summary)) }.isFailure)
        assertTrue(runCatching { parseTopicReview(closed, result("keep", goal, "s1" to "找来一面镜子", outcome, title = title, summary = summary)) }.isFailure)
    }

    @Test fun intermediateBatchCannotDissolve() {
        val draft = result("draft", title = "累计纪要", summary = "此前只有一条交代。")
        assertTrue(parseTopicReview(batch(last = false), draft) is TopicReview.Draft)
        assertTrue(runCatching { parseTopicReview(batch(last = false), result("dissolve")) }.isFailure)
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
            val batch = TopicBatch(rows, endsAtSilence = true)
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
        val result = propose(TopicBatch(listOf(discussion)), "1")
        assertEquals(listOf(discussion.id), result.topics.single().sources)
    }

    @Test fun singleReplyCanContinueAnEstablishedTopic() = runBlocking {
        val previous = topic.copy(closed = false)
        val reply = row.copy(id = "reply", startedAt = 2000, endedAt = 3000, text = "我来负责回归测试。")
        val earlier = row.copy(text = "定在周五发布。测试环境已经准备好，谁来负责回归？")
        val result = propose(TopicBatch(listOf(reply), listOf(TopicContinuation(previous, listOf(earlier)))), "1", continuation = "p1")
        assertEquals(previous.id, result.topics.single().continuationId)
        assertEquals(listOf(reply.id), result.topics.single().sources)
    }

    @Test fun finalReviewRejectsAKeepWithoutSubstantiveProgress() {
        val exchange = row.copy(text = "讲个故事吧。我给你讲个。嗯。")
        val closed = batch().copy(rows = listOf(exchange))
        val keep = result("keep", "s1" to "讲个故事吧", "s1" to "我给你讲个", title = "讲故事", summary = "说了想听故事。")
        assertTrue(runCatching { parseTopicReview(closed, keep) }.isFailure)
        val padded = result("keep", "s1" to "讲个故事吧", "s1" to "我给你讲个", "s1" to "嗯", title = "故事", summary = "想听故事。")
        assertTrue(runCatching { parseTopicReview(closed, padded) }.isFailure)
        assertEquals(TopicReview.Dissolve, parseTopicReview(closed, result("dissolve")))
    }

    @Test fun interveningConversationDoesNotCloseAnEligibleTopic() = runBlocking {
        withTopicStore { context ->
            val repair = row.copy(id = "repair", text = "点读笔报了同码。试着改包名。改完仍报同码。")
            val aside = row.copy(id = "aside", startedAt = 6_000, endedAt = 7_000, text = "有哪个优惠券？这张只适用大盒。那买大盒。")
            val returning = row.copy(id = "return", startedAt = 10_000, endedAt = 11_000, text = "同码提示又来了。先删这个点读包试试。")
            for (segment in listOf(repair, aside)) {
                MemoryStore.save(context, segment)
                val fresh = checkNotNull(MemoryTopics.next(context, segment.endedAt))
                MemoryTopics.commit(context, fresh, listOf(TopicDraft(listOf(segment.id), provisionalTitle = segment.id)))
            }
            MemoryStore.save(context, returning)
            val resumed = checkNotNull(MemoryTopics.next(context, returning.endedAt))
            assertEquals(listOf(aside.id, repair.id), resumed.recentTopics.map { it.topic.id })
            assertEquals(listOf(aside.id), resumed.interveningContext.map { it.id })
            val grouped = propose(resumed, "1", continuation = "p2")
            MemoryTopics.commit(context, resumed, grouped.topics, grouped.pendingFrom)
            SessionStore.locked(context) { db ->
                assertEquals(listOf(repair.id, returning.id), MemoryTopics.sourceIds(db, repair.id))
                assertEquals(listOf(aside.id), MemoryTopics.sourceIds(db, aside.id))
                assertFalse(checkNotNull(MemoryTopics.topic(db, repair.id)).closed)
            }
            MemoryTopics.closeIdleTopics(context, aside.endedAt + TOPIC_SILENCE_MILLIS)
            SessionStore.locked(context) { db ->
                assertTrue(checkNotNull(MemoryTopics.topic(db, aside.id)).closed)
                assertFalse(checkNotNull(MemoryTopics.topic(db, repair.id)).closed)
            }
            val late = returning.copy(id = "late", startedAt = returning.endedAt + TOPIC_SILENCE_MILLIS,
                endedAt = returning.endedAt + TOPIC_SILENCE_MILLIS + 1)
            MemoryStore.save(context, late)
            assertTrue(checkNotNull(MemoryTopics.next(context, late.endedAt)).recentTopics.isEmpty())
        }
    }

    @Test fun undoDissolveRequeuesTheRestoredAutomaticSummary() = runBlocking {
        withTopicStore { context ->
            MemoryStore.save(context, row)
            SessionStore.locked(context) { db ->
                db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed,summary_origin) VALUES (?,?,?,?,?,1,1,'generated')",
                    arrayOf(topic.id, "已保存的标题", "已保存的正文", row.startedAt, row.endedAt))
                db.execSQL("INSERT INTO memory_topic_source VALUES (?,?)", arrayOf(row.id, topic.id))
                val dissolve = TopicChanges.plan(db, topic.id, 1, title = null)
                TopicChanges.apply(db, dissolve)
                assertNull(MemoryTopics.topic(db, topic.id))
                TopicChanges.apply(db, TopicChanges.undo(db, dissolve))
            }
            val restored = checkNotNull(ClosedTopicSummaries.next(context))
            assertEquals("已保存的正文", restored.topic.summary)
            assertNull(restored.previous)
            assertEquals(listOf(row.id), restored.rows.map { it.id })
        }
    }

    @Test fun earlierProgressSurvivesDraftCheckpoint() = runBlocking {
        withTopicStore { context ->
            val opening = row.copy(id = "opening", text = "手机壳会发光吗？我们一起到暗处试一下。")
            val outcome = row.copy(id = "outcome", startedAt = 2_000, endedAt = 3_000, text = "试过了，这个不发光。")
            val rows = listOf(opening, outcome)
            rows.forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(rows, endsAtSilence = true),
                listOf(TopicDraft(rows.map { it.id }, provisionalTitle = "测试手机壳")))
            val initial = checkNotNull(ClosedTopicSummaries.next(context)).copy(rows = listOf(opening), last = false)
            val draft = parseTopicReview(initial, result("draft", "s1" to "手机壳会发光吗", "s1" to "一起到暗处试一下",
                title = "测试手机壳", summary = "一起到暗处测试。"))
            ClosedTopicSummaries.commit(context, initial, draft)
            val final = checkNotNull(ClosedTopicSummaries.next(context))
            assertEquals(listOf(outcome.id), final.rows.map { it.id })
            assertEquals(listOf(opening.id, opening.id), final.priorProgress.map { it.sourceId })
            val review = parseTopicReview(final, result("keep", "p1" to "手机壳会发光吗", "p2" to "一起到暗处试一下",
                "s1" to "这个不发光", title = "测试手机壳", summary = "在暗处测试后发现不发光。"))
            ClosedTopicSummaries.commit(context, final, review)
            assertNull(ClosedTopicSummaries.next(context))
        }
    }

    @Test fun usefulRecollectionRequiresVerbatimSubjectAndFactFromLinkedSources() = runBlocking {
        val device = JSONObject().put("id", "device").put("text", "这支点读笔现在插在电脑上了。")
        val step = JSONObject().put("id", "step").put("text", "不开机电脑就连不上。")
        val tool = MemoryExtractionTool(mapOf("device" to device, "step" to step), emptyMap()) { _, _, _ -> error("not a structured card") }
        val card = JSONObject().put("title", "点读笔连接电脑前需开机")
            .put("content", "这支点读笔开机后，电脑才能连接。")
            .put("sources", JSONArray(listOf("device", "step")))
            .put("subject_quote", "点读笔").put("fact_quote", "不开机电脑就连不上")
            .put("retrieval", JSONObject().put("subject", "点读笔").put("question", "电脑识别不到点读笔时怎么办？")
                .put("answer_quote", "点读笔开机后，电脑才能连接"))
        fun batch(card: JSONObject) = JSONObject().put("cards", JSONArray().put(card))
        val note = tool.execute(batch(card)).single()
        assertEquals("note", note.getString("category"))
        assertFalse(note.has("subject_quote"))
        assertFalse(note.has("retrieval"))
        assertTrue(runCatching { tool.execute(batch(JSONObject(card.toString()).put("sources", JSONArray(listOf("step"))))) }.isFailure)
        assertTrue(runCatching { tool.execute(batch(JSONObject(card.toString()).put("fact_quote", "必须用原装线"))) }.isFailure)
    }

    @Test fun recollectionMustContainTheScopeAndAnswerInTheVisibleCard() = runBlocking {
        val source = JSONObject().put("id", "source").put("text", "订单回调地址要先加入白名单。")
        val tool = MemoryExtractionTool(mapOf("source" to source), emptyMap()) { _, _, _ -> error("not a structured card") }
        val card = JSONObject().put("title", "订单回调接入条件").put("content", "订单回调地址要先加入白名单。")
            .put("sources", JSONArray().put("source")).put("subject_quote", "订单回调地址").put("fact_quote", "先加入白名单")
            .put("retrieval", JSONObject().put("subject", "订单回调").put("question", "接入订单回调前要配置什么？")
                .put("answer_quote", "地址要先加入白名单"))
        fun batch(card: JSONObject) = JSONObject().put("cards", JSONArray().put(card))
        assertEquals(1, tool.execute(batch(card)).size)
        val unscoped = JSONObject(card.toString()).put("title", "回调地址要求").put("content", "地址要先加入白名单。")
        val incomplete = JSONObject(card.toString()).put("content", "讨论了订单回调接入。")
        val missingCheck = JSONObject(card.toString()).apply { remove("retrieval") }
        val vagueQuestion = JSONObject(card.toString()).apply { getJSONObject("retrieval").put("question", "当时聊了什么？") }
        for (invalid in listOf(unscoped, incomplete, missingCheck, vagueQuestion)) {
            assertTrue(runCatching { tool.execute(batch(invalid)) }.isFailure)
        }
        assertTrue(tool.execute(JSONObject().put("cards", JSONArray())).isEmpty())
    }

    @Test fun shortSingleSourceItemStillQualifies() = runBlocking {
        val source = JSONObject().put("id", "source").put("started_at", 1_000).put("text", "眼镜在书桌抽屉。")
        val tool = MemoryExtractionTool(mapOf("source" to source), emptyMap()) { _, draft, _ ->
            JSONObject().put("category", "item").put("items", draft.getJSONObject("data").getJSONArray("items"))
        }
        val card = JSONObject().put("title", "眼镜的位置").put("content", "眼镜在书桌抽屉。")
            .put("sources", JSONArray().put("source")).put("subject_quote", "眼镜").put("fact_quote", "在书桌抽屉")
            .put("retrieval", JSONObject().put("subject", "眼镜").put("question", "眼镜放在哪里？")
                .put("answer_quote", "书桌抽屉"))
            .put("structured", JSONObject().put("category", "item").put("data", JSONObject().put("items", JSONArray().put(
                JSONObject().put("name", "眼镜").put("location", "书桌抽屉")))))
        val item = tool.execute(JSONObject().put("cards", JSONArray().put(card))).single()
        assertEquals("item", item.getString("category"))
        assertEquals("书桌抽屉", item.getJSONArray("items").getJSONObject(0).getString("location"))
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

    private suspend fun withTopicStore(block: suspend (Context) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "topic-review-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        try {
            block(context)
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    private suspend fun propose(batch: TopicBatch, vararg sources: String, continuation: String = ""): TopicPartition {
        val payload = JSONObject().put("pending_from", "").put("topics", JSONArray().put(JSONObject()
            .put("sources", JSONArray(sources.toList())).put("title", "候选主题").put("continuation", continuation)))
        return TopicPartitionSkill.partition(batch, AiConfig(model = "replay-only"),
            execution = TaskExecution(commit = { _, _ -> })) { _, _, _ ->
            JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
                .put("type", "function_call").put("name", "partition_topics").put("call_id", "test-partition")
                .put("arguments", payload.toString()))).toString()
        }
    }
}
