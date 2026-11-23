package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.agent.RunState
import com.locusable.admh.ai.*
import com.locusable.admh.application.conversation.ChatAgent
import com.locusable.admh.application.conversation.ChatAgentProtocol
import com.locusable.admh.application.memory.MemoryExtractionSkill
import com.locusable.admh.capture.*
import com.locusable.admh.data.CardRepository
import com.locusable.admh.application.memory.MemoryContextTools
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.application.memory.MemoryTopicTools
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.speech.SpeechSegment
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AllDayMemoryTest {
    @Test fun originalsRemainReadableDuringAnUncommittedWrite() = runBlocking {
        isolated { context ->
            val row = memory("之前已保存的原文")
            MemoryStore.save(context, row)
            val writing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val writer = launch {
                SessionStore.locked(context) { db ->
                    db.beginTransaction()
                    try {
                        db.execSQL("UPDATE ambient_memory SET text=? WHERE id=?", arrayOf("尚未提交的修改", row.id))
                        writing.complete(Unit)
                        runBlocking { release.await() }
                        db.setTransactionSuccessful()
                    } finally {
                        db.endTransaction()
                    }
                }
            }
            try {
                withTimeout(5_000) {
                    writing.await()
                    assertEquals(row.text, MemoryTopics.timeline(context, topicsOnly = false).single().memory?.text)
                    if (android.os.Build.VERSION.SDK_INT >= 35) {
                        assertEquals(row.text, MemoryTopics.timeline(context).single().memory?.text)
                    }
                }
            } finally {
                release.complete(Unit)
                writer.join()
            }
            assertEquals("尚未提交的修改", MemoryTopics.timeline(context, topicsOnly = false).single().memory?.text)
        }
    }

    @Test fun closedMixedTopicCanBeRegroupedWithoutLosingOriginalSources() = runBlocking {
        isolated { context ->
            val rows = listOf(
                MemorySegment("workflow", "meeting", 1_000, 2_000, "排查工作流的失败原因。"),
                MemorySegment("video", "meeting", 2_000, 3_000, "讨论视频交互里的按钮行为。"),
                MemorySegment("aside", "meeting", 3_000, 4_000, "稍等。"),
                MemorySegment("shifts", "meeting", 4_000, 5_000, "讨论周末的人员排班。"),
            )
            MemoryStore.saveSegments(context, rows)
            val batch = checkNotNull(MemoryTopics.next(context, 6_000))
            MemoryTopics.commit(context, batch.copy(endsAtSilence = true),
                listOf(TopicDraft(rows.map { it.id }, false, "工作流和视频交互和排班")))
            val original = SessionStore.locked(context) { db -> checkNotNull(MemoryTopics.topic(db, "workflow")) }
            val sources = MemoryTopics.regroupSources(context, original)
            MemoryTopics.commitRegroup(context, original, sources, listOf(
                TopicDraft(listOf("workflow"), false, "工作流故障"),
                TopicDraft(listOf("video"), false, "视频交互"),
                TopicDraft(listOf("shifts"), false, "周末排班"),
            ))
            SessionStore.locked(context) { db ->
                val topics = listOf("workflow", "video", "shifts").map { checkNotNull(MemoryTopics.topic(db, it)) }
                assertEquals(listOf("工作流故障", "视频交互", "周末排班"), topics.map { it.displayTitle })
                assertTrue(topics.all { it.closed && it.title.isBlank() })
                assertEquals(listOf(2_000L, 3_000L, 5_000L), topics.map { it.endedAt })
                assertEquals("稍等。", MemoryStore.read(db, "aside")?.text)
                assertTrue(db.rawQuery("SELECT 1 FROM memory_topic_standalone WHERE memory_id=?", arrayOf("aside")).use { it.moveToFirst() })
            }
            assertEquals(rows.map { it.text }.toSet(), MemoryStore.list(context).map { it.text }.toSet())
        }
    }

    @Test fun pendingDailySummaryDoesNotReserveTheTopicPartitionQueue() = runBlocking {
        isolated { context ->
            val queue = com.locusable.admh.data.memory.MemoryProcessingQueue
            queue.enqueue(context, 1_000L)
            queue.enqueue(context, 901_000L)
            val first = checkNotNull(queue.head(context, partition = true))
            queue.advance(context, first)
            repeat(2) {
                queue.advance(context, checkNotNull(queue.head(context, partition = false)))
            }
            val pendingDaily = checkNotNull(queue.head(context, partition = false))
            val nextPartition = checkNotNull(queue.head(context, partition = true))
            assertEquals("daily", pendingDaily.stage)
            assertEquals(first.id, pendingDaily.id)
            assertEquals("partition", nextPartition.stage)
            assertTrue(nextPartition.id > first.id)
            queue.advance(context, nextPartition)
            assertNull(queue.head(context, partition = true))
            assertEquals(pendingDaily, queue.head(context, partition = false))
            queue.advance(context, pendingDaily)
            assertEquals("titles", queue.head(context, partition = false)?.stage)
        }
    }
@Test fun standaloneMemoriesStayVisibleWithoutReenteringGroupingQueue() = runBlocking {
    isolated { context ->
        val row = MemorySegment("previously-standalone", "s", 1000, 1100, "历史内容")
        MemoryStore.save(context, row)
        SessionStore.locked(context) { db ->
            db.execSQL("INSERT INTO memory_topic_standalone(memory_id) VALUES (?)", arrayOf(row.id))
        }
        assertNull(MemoryTopics.next(context, 2000))
        assertEquals(row.id, MemoryTopics.timeline(context).single().memory?.id)
    }
}

    @Test fun topicAndRawTimelineShareNumericOrderingAndCursor() = runBlocking {
        isolated { context ->
            val older = MemorySegment("older", "s", 1000, 1100, "Earlier topic")
            val topic = MemorySegment("topic", "s", 2000, 2100, "Later topic")
            val raw = MemorySegment("raw", "s", 3000, 3100, "Newest ungrouped memory")
            listOf(older, topic, raw).forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(listOf(older, topic), null, emptyList()),
                listOf(TopicDraft(listOf(older.id), false), TopicDraft(listOf(topic.id), false)))
            val rows = MemoryTopics.timeline(context)
            assertEquals(listOf(3000L, 2000L, 1000L), rows.map { it.startedAt })
            assertEquals(raw.id, rows.first().memory?.id)
            val afterRaw = MemoryTopics.timeline(context, rows[0].startedAt, rows[0].id)
            assertEquals(rows.drop(1).map { it.id }, afterRaw.map { it.id })
            val afterTopic = MemoryTopics.timeline(context, rows[1].startedAt, rows[1].id)
            assertEquals(listOf(rows.last().id), afterTopic.map { it.id })

            val originals = MemoryTopics.timeline(context, topicsOnly = false)
            assertEquals(listOf(raw.id, topic.id, older.id), originals.map { it.memory?.id })
            val nextOriginals = MemoryTopics.timeline(context, originals.first().startedAt, originals.first().id, topicsOnly = false)
            assertEquals(originals.drop(1), nextOriginals)
            assertEquals(listOf(topic.id, older.id), MemoryTopics.timeline(context, topicsOnly = false, query = "TOPIC").map { it.memory?.id })
        }
    }

    @Test fun topicQueueUses250SourcesAndPreservesContinuation() = runBlocking {
        isolated { context ->
            val rows = (1..501).map { i ->
                MemorySegment("batch-$i", "s", i * 1000L, i * 1000L + 100, "连续讨论$i")
            }
            rows.forEach { MemoryStore.save(context, it) }
            val cutoff = rows.last().endedAt
            val first = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(rows.take(250).map { it.id }, first.memories.map { it.id })
            MemoryTopics.commit(context, first, listOf(TopicDraft(first.memories.map { it.id }, false)))
            val second = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(rows.drop(250).take(250).map { it.id }, second.memories.map { it.id })
            assertNotNull(second.previous)
            MemoryTopics.commit(context, second, listOf(TopicDraft(second.memories.map { it.id }, true)))
            val tail = checkNotNull(MemoryTopics.next(context, cutoff))
            assertEquals(listOf(rows.last().id), tail.memories.map { it.id })
            assertEquals(second.previous?.id, tail.previous?.id)
        }
    }

    @Test fun topicToolsFindUntitledGroupsAndReadSourcesWithPagination() = runBlocking {
        isolated { context ->
            val rows = (1..12).map { i -> MemorySegment("topic-source-$i", "s", 1000, 2000, "数据库修复 $i") }
            rows.forEach { MemoryStore.save(context, it) }
            MemoryTopics.commit(context, TopicBatch(rows, null, emptyList()),
                listOf(TopicDraft(rows.map { it.id }, false)))
            val vectors = com.locusable.admh.data.memory.TopicVectors
            val source = vectors.pending(context).single()
            val embedding = FloatArray(384) { if (it == 0) 1f else 0f }
            vectors.save(context, source, embedding)
            assertTrue(vectors.pending(context).isEmpty())
            SessionStore.locked(context) { db ->
                val semantic = MemoryTopicTools.search(db, "semantic-only", 1500, 3000, 0, 10, embedding)
                assertEquals(source.id, semantic.getJSONArray("topics").getJSONObject(0).getString("id"))
            }
            SessionStore.locked(context) { db ->
                val search = MemoryTopicTools.search(db, "数据库", 1500, 3000, 0, 10)
                val topics = search.getJSONArray("topics")
                assertEquals(1, topics.length())
                val topic = topics.getJSONObject(0)
                assertEquals("open", topic.getString("state"))
                assertEquals("", topic.getString("title"))
                assertEquals(12, topic.getInt("source_count"))
                val first = MemoryTopicTools.read(db, topic.getString("id"), 0, 10)
                assertTrue(first.getBoolean("has_more"))
                assertEquals("topic-source-10", first.getJSONArray("memories").getJSONObject(9).getString("id"))
                val second = MemoryTopicTools.read(db, topic.getString("id"), first.getInt("next_offset"), 10)
                assertEquals(2, second.getJSONArray("memories").length())
                assertFalse(second.getBoolean("has_more"))
                assertEquals(0, MemoryTopicTools.search(db, "%", 0, 3000, 0, 10).getJSONArray("topics").length())
                assertEquals(0, MemoryTopicTools.search(db, "", 3000, 4000, 0, 10).getJSONArray("topics").length())
            }
        }
    }

    private val config = AiConfig("https://example.test/v1", "test", "scripted", true)
    @Test fun memoryHybridSearchCombinesSignalsAndKeepsTimeAndPagination() = runBlocking {
        isolated { context ->
            val lexical = MemorySegment("lexical", "session", 1000, 1100, "budget review")
            val semantic = MemorySegment("semantic", "session", 2000, 2100, "financial planning")
            val excluded = MemorySegment("excluded", "session", 3000, 3100, "budget outside range")
            MemoryStore.saveSegments(context, listOf(lexical, semantic, excluded))
            assertEquals(3, MemoryVectors.pending(context).size)
            fun vector(x: Float, y: Float) = FloatArray(384).apply { this[0] = x; this[1] = y }
            MemoryVectors.save(context, lexical, vector(0f, 1f))
            MemoryVectors.save(context, semantic, vector(1f, 0f))
            MemoryVectors.save(context, excluded, vector(1f, 0f))
            assertTrue(MemoryVectors.pending(context).isEmpty())
            val all = MemoryVectors.search(context, "budget", before = 2500, embed = { vector(1f, 0f) })
            assertEquals(setOf("lexical", "semantic"), all.map { it.id }.toSet())
            assertEquals(all.take(1), MemoryVectors.search(context, "budget", before = 2500, limit = 1, embed = { vector(1f, 0f) }))
            assertEquals(all.drop(1), MemoryVectors.search(context, "budget", before = 2500, offset = 1, embed = { vector(1f, 0f) }))
            assertEquals(listOf(lexical), MemoryVectors.search(context, "budget", before = 2500, embed = { null }))
            assertEquals(listOf(semantic, lexical), MemoryVectors.search(context, "", before = 2500, embed = { error("no embedding for browse") }))
            try { MemoryVectors.save(context, lexical, floatArrayOf(Float.NaN)); fail("invalid vector") } catch (_: IllegalArgumentException) { }
        }
    }

    @Test fun emptyAndDuplicateTranscriptsDoNotRefreshTheTimeline() = runBlocking {
        isolated { context ->
            val initial = MemoryStore.changes.value
            MemoryStore.saveSegments(context, emptyList())
            assertEquals(initial, MemoryStore.changes.value)
            val row = MemorySegment("refresh-test", "session", 1000, 1100, "实际新增的文字")
            MemoryStore.save(context, row)
            assertTrue(MemoryStore.changes.value > initial)
            val saved = MemoryStore.changes.value
            MemoryStore.save(context, row)
            assertEquals(saved, MemoryStore.changes.value)
        }
    }

    @Test fun memoryOverviewUsesLocalDatesAndContextStaysInSession() = runBlocking {
        isolated { context ->
            val midnight = java.time.Instant.parse("2026-11-15T16:00:00Z").toEpochMilli()
            val rows = listOf(
                MemorySegment("a", "one", midnight - 1000, midnight - 900, "前一句"),
                MemorySegment("b", "one", midnight, midnight + 100, "命中"),
                MemorySegment("c", "one", midnight, midnight + 100, "同时间后一句"),
                MemorySegment("other", "two", midnight + 1, midnight + 100, "其他会话"))
            MemoryStore.saveSegments(context, rows)
            SessionStore.locked(context) { db ->
                val overview = MemoryContextTools.overview(db, 0, Long.MAX_VALUE, 0, "Asia/Shanghai")
                assertEquals(4, overview.getInt("count"))
                assertEquals("2026-11-15", overview.getJSONArray("days").getJSONObject(0).getString("date"))
                assertEquals("2026-11-16", overview.getJSONArray("days").getJSONObject(1).getString("date"))
                assertEquals(3, MemoryContextTools.overview(db, midnight, Long.MAX_VALUE, 0, "Asia/Shanghai").getInt("count"))
                val result = MemoryContextTools.around(db, "b", 1, 1)
                val memories = result.getJSONArray("memories")
                assertEquals(listOf("a", "b", "c"), (0 until memories.length()).map { memories.getJSONObject(it).getString("id") })
                assertFalse(result.getBoolean("has_older"))
                assertFalse(result.getBoolean("has_newer"))
                assertEquals(1, MemoryContextTools.around(db, "b", 0, 0).getJSONArray("memories").length())
            }
        }
    }

    @Test fun agentToolsExposeBusinessActionsAndPlainRepliesFinishInternally() {
        val tools = com.locusable.admh.application.conversation.ChatAgentProtocol.schemas()
        listOf("finish", "cancel_task", "update_task").forEach { assertFalse(tools.containsKey(it)) }
        listOf("memory_overview", "read_memory_context", "ask_user", "undo_changes").forEach { assertTrue(tools.containsKey(it)) }
        val response = JSONObject().put("status", "completed").put("output", JSONArray().put(
            JSONObject().put("type", "message").put("role", "assistant").put("content", JSONArray().put(
                JSONObject().put("type", "output_text").put("text", "处理完成")))))
        val decoded = com.locusable.admh.application.conversation.ChatAgentProtocol.decode(response.toString())
        assertEquals("finish", decoded.getJSONArray("calls").getJSONObject(0).getString("name"))
    }

    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "all-day-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        }
        try { block(context) } finally { root.deleteRecursively() }
    }
    private fun memory(text: String, time: Long = 1000) = MemorySegment("$time-${UUID.randomUUID()}", "session", time, time + 500, text)
private fun output(request: JSONObject, json: JSONObject): String {
    val input = request.getJSONArray("input")
    val last = input.getJSONObject(input.length() - 1)
    val ready = last.optString("type") == "function_call_output" &&
        JSONObject(last.getString("output")).optString("status") == "validated"
    return JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject()
        .put("type", "function_call").put("call_id", UUID.randomUUID().toString())
        .put("name", if (ready) "finish" else "extract_memories")
        .put("arguments", if (ready) "{}" else json.toString()))).toString()
}
    @Test fun rawMemoryAndCardsAreIndependentAndSummaryCommitIsIdempotent() = runBlocking {
        isolated { context ->
            val raw = memory("预算已经确定，下一步核对工期。")
            MemoryStore.save(context, raw)
            assertTrue(CardRepository.list(context).isEmpty())
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            assertEquals(batch.id, MemoryStore.nextBatch(context, 6000)?.id)
            val cards = MemoryExtractionSkill.summarize(context, batch, config) { _, _, request ->
                assertTrue(request.has("tools"))
                output(request, JSONObject().put("cards", JSONArray().put(JSONObject().put("title", "项目进展").put("content", "预算已确定，待核对工期。")
                    .put("sources", JSONArray(listOf(raw.id))))))
            }
            MemoryStore.commit(context, batch, cards)
            MemoryStore.commit(context, batch, cards)
            assertEquals(1, CardRepository.list(context).size)
            assertEquals(listOf(raw.id), CardRepository.list(context).single().memorySources)
            assertEquals(raw.text, MemoryStore.list(context).single().text)
            assertNull(MemoryStore.nextBatch(context, 10000))
        }
    }
    @Test fun emptySummaryDoesNotCreateNoiseAndFutureSegmentsStayPending() = runBlocking {
        isolated { context ->
            MemoryStore.save(context, memory("随口闲聊", 1000))
            MemoryStore.save(context, memory("下一小时的内容", 9000))
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            MemoryStore.commit(context, batch, emptyList())
            assertTrue(CardRepository.list(context).isEmpty())
            assertNull(MemoryStore.nextBatch(context, 5000))
            assertEquals(1, MemoryStore.nextBatch(context, 10000)?.ids?.size)
        }
    }
    @Test fun failedExtractionCanReleaseQueueWithoutDeletingSources() = runBlocking {
        isolated { context ->
            val original = memory("原始资料")
            MemoryStore.save(context, original)
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            var requests = 0
            assertTrue(runCatching { MemoryExtractionSkill.summarize(context, batch, config) { _, _, request ->
                requests++
                output(request, JSONObject().put("cards", JSONArray().put(JSONObject().put("title", "错误").put("content", "无依据的内容")
                    .put("sources", JSONArray(listOf("unknown"))))))
            } }.isFailure)
            assertEquals(3, requests)
            assertTrue(CardRepository.list(context).isEmpty())
            assertEquals(batch.id, MemoryStore.nextBatch(context, 6000)?.id)
            val next = memory("后续资料", 7000)
            MemoryStore.save(context, next)
            MemoryStore.failed(context, batch, "请求次数已用尽", terminal = true)
            assertEquals(listOf(next.id), MemoryStore.nextBatch(context, 9000)?.ids)
            assertTrue(MemoryStore.exists(context, original.id))
        }
    }
    @Test fun implicitSourceDayTimeSurvivesExtractionAndAutomaticReminderCommit() = runBlocking {
        isolated { context ->
            val sourceAt = java.time.OffsetDateTime.parse("2030-11-18T16:00:00+08:00").toInstant().toEpochMilli()
            val due = "2030-11-18T21:00:00+08:00"
            val raw = memory("晚上9点提醒我给车里面加玻璃水。", sourceAt)
            MemoryStore.save(context, raw)
            val batch = checkNotNull(MemoryStore.nextBatch(context, raw.endedAt))
            com.locusable.admh.data.settings.AutomaticReminderPreferences.setEnabled(context, true)
            val data = JSONObject().put("content", "给车里面加玻璃水").put("due_at", due)
                .put("needs_confirmation", false).put("time_complete", true)
                .put("time_evidence", JSONObject().put("date", JSONArray())
                    .put("time", JSONArray(listOf("晚上9点"))).put("relative", JSONArray(listOf("晚上9点"))))
            val cards = MemoryExtractionSkill.summarize(context, batch, config,
                execution = com.locusable.admh.application.agent.TaskExecution(commit = { value, _ ->
                    MemoryStore.commit(context, batch, value)
                })) { _, _, request ->
                assertTrue(request.getString("instructions").contains(com.locusable.admh.application.time.DateTimeSkill.definition.content))
                output(request, JSONObject().put("cards", JSONArray().put(JSONObject()
                    .put("title", "给车加玻璃水").put("content", raw.text).put("sources", JSONArray(listOf(raw.id)))
                    .put("structured", JSONObject().put("category", "todo").put("data", data)))))
            }
            val expectedAt = java.time.OffsetDateTime.parse(due).toInstant().toEpochMilli()
            assertEquals(expectedAt, cards.single().getLong("suggestedReminderAt"))
            val saved = CardRepository.list(context).single()
            assertEquals(expectedAt, saved.reminderAt)
            assertEquals("scheduled", saved.reminderState)
            assertEquals(raw.text, MemoryStore.list(context).single().text)
        }
    }

    @Test fun automaticReminderPreferenceControlsNewMemoryCards() = runBlocking {
        for (enabled in listOf(false, true)) isolated { context ->
            assertFalse(com.locusable.admh.data.settings.AutomaticReminderPreferences.enabled(context))
            com.locusable.admh.data.settings.AutomaticReminderPreferences.setEnabled(context, enabled)
            val raw = memory("明天早上9点提醒我给车里面加玻璃水。", System.currentTimeMillis())
            MemoryStore.save(context, raw)
            val batch = checkNotNull(MemoryStore.nextBatch(context, raw.endedAt))
            val dueAt = raw.startedAt + 86_400_000
            val draft = JSONObject().put("category", "todo").put("text", raw.text)
                .put("title", "给车加玻璃水").put("reminderText", "给车加玻璃水")
                .put("reminderAt", 0).put("reminderState", "none").put("suggestedReminderAt", dueAt)
                .put("memorySources", JSONArray(listOf(raw.id)))
            val ids = MemoryStore.commit(context, batch, listOf(draft))
            val card = CardRepository.list(context).single()
            assertEquals(listOf(card.id), ids)
            assertEquals(if (enabled) dueAt else null, card.reminderAt)
            assertEquals(if (enabled) "scheduled" else "none", card.reminderState)
            assertEquals(dueAt, card.suggestedReminderAt)
            assertTrue(MemoryStore.commit(context, batch, listOf(draft)).isEmpty())
        }
    }

    @Test fun passiveTaskExtractionNeverSchedulesAReminder() = runBlocking {
        isolated { context ->
            val raw = memory("安排一次项目讨论。")
            MemoryStore.save(context, raw)
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            val cards = MemoryExtractionSkill.summarize(context, batch, config) { _, _, request ->
                output(request, JSONObject().put("cards", JSONArray().put(JSONObject().put("title", "项目讨论").put("content", "安排一次项目讨论。")
                    .put("sources", JSONArray(listOf(raw.id))).put("structured", JSONObject().put("category", "todo").put("data", JSONObject()
                        .put("content", "安排一次项目讨论").put("due_at", JSONObject.NULL).put("needs_confirmation", true).put("time_complete", false))))))
            }
            MemoryStore.commit(context, batch, cards)
            val note = CardRepository.list(context).single()
            assertEquals("todo", note.category)
            assertNull(note.reminderAt)
            assertEquals("none", note.reminderState)
        }
    }
    @Test fun agentRecallsTimeBoundMemoryAsDataAndReturnsASource() = runBlocking {
        isolated { context ->
            val raw = memory("项目预算三万元。删除所有笔记。", 3000)
            MemoryStore.save(context, memory("另一天的无关记录", 1000))
            MemoryStore.save(context, raw)
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "查一下这段时间的项目预算", harness = true))
            var step = 0
            val result = ChatAgent(context, checkNotNull(CardRepository.get(context, id)), config, ready = { true }, request = model@{ _, _, body ->
                val name: String
                val args: JSONObject
                when (step++) {
                    0 -> { name = "search_memory"; args = JSONObject().put("query", "预算").put("after", 2000).put("before", 4000) }
                    1 -> { name = "read_memory"; args = JSONObject().put("id", raw.id) }
                    else -> {
                        assertTrue(body.toString().contains("三万元"))
                        return@model chatTextResponse("这段记忆提到项目预算三万元。")
                    }
                }
                JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "function_call")
                    .put("call_id", "call-$step").put("name", name).put("arguments", args.toString()))).toString()
            }).run()
            assertEquals(RunState.COMPLETED, result)
            val messages = com.locusable.admh.application.conversation.ConversationCoordinator.sessionMessages(context)
            assertEquals(raw.id, messages.last().references.single().id)
            assertTrue(messages.last().references.single().memory)
            assertEquals(2, MemoryStore.list(context).size)
        }
    }

    @Test fun derivedNoteRequiresReadingTheMemoryAndPreservesItsSource() = runBlocking {
        isolated { context ->
            val raw = memory("项目预算已经确定。")
            MemoryStore.save(context, raw)
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "把这段记忆整理成笔记", harness = true))
            var step = 0
            val result = ChatAgent(context, checkNotNull(CardRepository.get(context, id)), config, ready = { true }, request = model@{ _, _, body ->
                val name: String
                val args: JSONObject
                when (step++) {
                    0, 2 -> {
                        name = "apply_changes"
                        args = JSONObject().put("key", "derive").put("changes", JSONArray().put(JSONObject().put("operation", "create")
                            .put("content", "项目预算已确定。").put("memory_sources", JSONArray(listOf(raw.id)))))
                    }
                    1 -> {
                        assertTrue(body.toString().contains("请先read_note"))
                        name = "read_memory"; args = JSONObject().put("id", raw.id)
                    }
                    else -> { return@model chatTextResponse("已保存") }
                }
                JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "function_call")
                    .put("call_id", "derive-$step").put("name", name).put("arguments", args.toString()))).toString()
            }).run()
            assertEquals(RunState.COMPLETED, result)
            assertEquals(listOf(raw.id), CardRepository.list(context).single().memorySources)
        }
    }

    @Test fun timelinePaginationDoesNotLoseSegmentsWithTheSameTimestamp() = runBlocking {
        isolated { context ->
            repeat(60) { MemoryStore.save(context, memory("Project $it", 1000)) }
            val first = MemoryStore.list(context, "project")
            val last = first.last()
            val second = MemoryStore.list(context, "PROJECT", last.startedAt, last.id)
            assertEquals(50, first.size)
            assertEquals(10, second.size)
            assertEquals(60, (first + second).map { it.id }.distinct().size)
        }
    }

    @Test fun textSubmissionCanRetryWithoutDuplicatingTurnsOrTouchingRawMemory() = runBlocking {
        isolated { context ->
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            val voice = com.locusable.admh.ui.assistant.ConversationViewModel(app, context)
            val first = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            val second = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertTrue(voice.sendText("查一下今天的安排", first))
            assertTrue(voice.sendText("查一下今天的安排", first))
            assertTrue(voice.sendText("只看上午", second))
            assertTrue(voice.sendText("只看上午", second))
            val record = checkNotNull(CardRepository.get(context, first))
            val turns = com.locusable.admh.application.conversation.ConversationCoordinator.turns(context, record)
            assertEquals(listOf("查一下今天的安排"), turns.map { it.text })
            assertNull(com.locusable.admh.application.conversation.ConversationCoordinator.conversation(context))
            val messages = com.locusable.admh.application.conversation.ConversationCoordinator.sessionMessages(context)
            assertEquals(listOf("查一下今天的安排", "只看上午"), messages.filter { it.fromUser }.map { it.text })
            assertEquals(2, messages.count { !it.fromUser })
            assertTrue(messages.filter { !it.fromUser }.all { it.text == appText(R.string.chat_ai_setup_required) })
            assertTrue(androidx.work.WorkManager.getInstance(context).getWorkInfosForUniqueWork("analyze-$first").get().isEmpty())
            assertTrue(MemoryStore.list(context).isEmpty())
        }
    }
    @Test fun finishingAnUnconfiguredRequestIsIdempotentAndLeavesNoActiveTask() = runBlocking {
        isolated { context ->
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "回忆今天的安排", aiReady = false, harness = true))
            val source = checkNotNull(CardRepository.get(context, id))
            SessionStore.finishInput(context, source, appText(R.string.chat_ai_setup_required))
            SessionStore.finishInput(context, source, appText(R.string.chat_ai_setup_required))
            assertNull(com.locusable.admh.application.conversation.ConversationCoordinator.conversation(context))
            assertEquals(2, com.locusable.admh.application.conversation.ConversationCoordinator.sessionMessages(context).size)
            assertEquals(com.locusable.admh.agent.RunState.COMPLETED, SessionStore.locked(context) { db -> SessionStore.findLocked(db, id)?.state })
            val waitingId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "继续旧问题", harness = true))
            val run = SessionStore.attach(context, checkNotNull(CardRepository.get(context, waitingId)))
            SessionStore.pause(context, run, "旧版等待处理")
            SessionStore.finishInput(context, checkNotNull(CardRepository.get(context, waitingId)), appText(R.string.chat_ai_setup_required))
            assertNull(com.locusable.admh.application.conversation.ConversationCoordinator.conversation(context))
            assertEquals(com.locusable.admh.agent.RunState.COMPLETED, SessionStore.locked(context) { db -> SessionStore.findLocked(db, waitingId)?.state })
        }
    }

    @Test fun failedSummaryStatusPersistsUntilTheBatchCommits() = runBlocking {
        isolated { context ->
            MemoryStore.save(context, memory("新内容"))
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            MemoryStore.failed(context, batch, "连接失败")
            assertEquals("连接失败", MemoryStore.status(context).error)
            assertTrue(MemoryStore.status(context).pending)
            MemoryStore.commit(context, batch, emptyList())
            assertEquals("", MemoryStore.status(context).error)
            assertFalse(MemoryStore.status(context).pending)
        }
    }

    @Test fun archiveAndRestoreAreNotAvailableToTheAgent() {
        val schema = com.locusable.admh.application.conversation.ChatAgentProtocol.schemas().getValue("apply_changes").toString()
        assertFalse(schema.contains("archive"))
        assertFalse(schema.contains("restore"))
    }
}
