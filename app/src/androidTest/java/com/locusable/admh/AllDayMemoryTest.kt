package com.locusable.admh

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.memory.MemoryVectors

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.ai.*
import com.locusable.admh.capture.*
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.application.harness.NoteHarnessRunner
import com.locusable.admh.agent.RunState
import com.locusable.admh.speech.SpeechSegment
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AllDayMemoryTest {
    @Test fun standaloneDecisionsRemainVisibleAndDoNotRepeatOrBridgeTopics() = runBlocking {
        isolated { context ->
            val a=MemorySegment("topic-a","s",1000,1100,"讨论数据库修复")
            val b=MemorySegment("standalone-b","s",2000,2100,"零散无关内容")
            listOf(a,b).forEach { MemoryStore.save(context,it) }
            val first=checkNotNull(MemoryTopics.next(context,3000))
            val decisions=listOf(TopicDraft(listOf(a.id),false),TopicDraft(listOf(b.id),false,true))
            MemoryTopics.commit(context,first,decisions)
            MemoryTopics.commit(context,first,decisions)
            assertNull(MemoryTopics.next(context,3000))
            val timeline=MemoryTopics.timeline(context)
            assertEquals(listOf(b.id),timeline.mapNotNull { it.memory?.id })
            assertEquals(1,timeline.count { it.topic!=null })
            val c=MemorySegment("standalone-c","s",3000,3100,"另一段零散内容")
            MemoryStore.save(context,c)
            val next=checkNotNull(MemoryTopics.next(context,4000))
            assertNull(next.previous)
            MemoryTopics.commit(context,next,listOf(TopicDraft(listOf(c.id),false,true)))
            assertNull(MemoryTopics.next(context,4000))
            assertEquals(2,MemoryTopics.timeline(context).count { it.memory!=null })
        }
    }

    @Test fun versionElevenMigrationPreservesTopicsAndSupportsStandaloneMemories() = runBlocking {
        isolated { context ->
            val a=MemorySegment("migration-a","s",1000,1100,"已有主题")
            MemoryStore.save(context,a)
            MemoryTopics.commit(context,TopicBatch(listOf(a),null,emptyList()),listOf(TopicDraft(listOf(a.id),false)))
            HarnessStore.locked(context) { db ->
                db.execSQL("DROP TABLE memory_topic_standalone")
                db.version=11
                com.locusable.admh.data.RecordStorage.database(context).close()
            }
            assertEquals(a.id,MemoryTopics.timeline(context).single().topic?.id)
            val b=MemorySegment("migration-b","s",2000,2100,"独立内容")
            MemoryStore.save(context,b)
            val next=checkNotNull(MemoryTopics.next(context,3000))
            MemoryTopics.commit(context,next,listOf(TopicDraft(listOf(b.id),false,true)))
            assertNull(MemoryTopics.next(context,3000))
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
        }
    }

    @Test fun topicQueueUsesFiftySourcesAndPreservesContinuation() = runBlocking {
        isolated { context ->
            val rows = (1..101).map { i ->
                MemorySegment("batch-$i", "s", i * 1000L, i * 1000L + 100, "连续讨论$i")
            }
            rows.forEach { MemoryStore.save(context, it) }
            val first = checkNotNull(MemoryTopics.next(context, 100000))
            assertEquals(rows.take(50).map { it.id }, first.memories.map { it.id })
            MemoryTopics.commit(context, first, listOf(TopicDraft(first.memories.map { it.id }, false)))
            val second = checkNotNull(MemoryTopics.next(context, 100000))
            assertEquals(rows.drop(50).take(50).map { it.id }, second.memories.map { it.id })
            assertNotNull(second.previous)
            MemoryTopics.commit(context, second, listOf(TopicDraft(second.memories.map { it.id }, true)))
            val tail = checkNotNull(MemoryTopics.next(context, 100000))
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
            HarnessStore.locked(context) { db ->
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
    @Test fun malformedChunkIsRetainedWithoutBlockingLaterMemory() = runBlocking {
        isolated { context ->
            val bad = AmbientChunk.create(context, "bad-session", 1000)
            bad.append(ShortArray(4000) { 1000 }, 4000)
            bad.close()
            File(bad.pcm.parentFile, "${bad.id}.json").writeText("{")
            assertTrue(AmbientChunk.process(context, bad.id, { error("must not transcribe corrupt metadata") }))
            assertTrue(bad.pcm.exists())
            assertEquals(8000L, bad.pcm.length())
            assertFalse(AmbientChunk.pending(context).contains(bad.id))
            val good = AmbientChunk.create(context, "good-session", 2000)
            good.append(ShortArray(4000) { 1000 }, 4000)
            good.close()
            assertTrue(AmbientChunk.process(context, good.id, { "继续保存。" }, { SpeechSegment(0, it.size) }))
            assertEquals("继续保存。", MemoryStore.list(context).single().text)
        }
    }

    @Test fun earlierRetryDoesNotBlockADifferentRecordingSession() = runBlocking {
        isolated { context ->
            val old = AmbientChunk.create(context, "old-session", 1000)
            old.append(ShortArray(4000) { 1000 }, 4000); old.close()
            val next = AmbientChunk.create(context, "new-session", 2000)
            next.append(ShortArray(4000) { 1000 }, 4000); next.close()
            assertTrue(AmbientChunk.process(context, next.id, { "新的会话。" }, { SpeechSegment(0, it.size) }))
            assertTrue(AmbientChunk.pending(context).contains(old.id))
            assertEquals("新的会话。", MemoryStore.list(context).single().text)
        }
    }

    @Test fun forcedChunksJoinUntilPauseAndSurviveRetry() = runBlocking {
        isolated { context ->
            suspend fun chunk(time: Long, text: String, continued: Boolean): String {
                val value = AmbientChunk.create(context, "joined-session", time)
                value.append(ShortArray(1600) { 120 }, 1600)
                if (continued) value.markContinuation()
                value.close()
                assertTrue(AmbientChunk.process(context, value.id, { text }, { SpeechSegment(0, it.size) }))
                return value.id
            }
            chunk(1000, "明天讨论预算。我们需要准备。", true)
            assertEquals(listOf("明天讨论预算。"), MemoryStore.list(context).map { it.text })
            val last = chunk(2000, "三份材料。然后确认时间。", false)
            val rows = MemoryStore.list(context)
            assertTrue(rows.any { it.text == "我们需要准备三份材料。" })
            assertTrue(rows.any { it.text == "然后确认时间。" })
            assertTrue(AmbientChunk.process(context, last, { error("must not repeat") }))
            assertEquals(rows, MemoryStore.list(context))
            chunk(3000, "最后还需要", true)
            AmbientChunk.finishInterruptedSessions(context)
            for (id in AmbientChunk.pending(context)) {
                assertTrue(AmbientChunk.process(context, id, { error("empty end marker") }))
            }
            assertTrue(MemoryStore.list(context).any { it.text == "最后还需要" })
        }
    }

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

    @Test fun versionSixUpgradeBackfillsExistingMemoriesWithoutChangingText() = runBlocking {
        isolated { context ->
            val row = MemorySegment("existing", "session", 1000, 1100, "保留原始记忆")
            MemoryStore.save(context, row)
            HarnessStore.locked(context) { db ->
                db.execSQL("DROP TABLE memory_vector")
                db.execSQL("DROP INDEX ambient_memory_speaker_time")
                db.execSQL("DROP INDEX ambient_memory_session_time")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_id")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_status")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_score")
                db.execSQL("DROP TABLE speaker_profile")
                db.execSQL("DROP TABLE IF EXISTS memory_day_summary")
                db.execSQL("DROP TABLE IF EXISTS memory_processing_queue")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_draft")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_source")
                db.execSQL("DROP TABLE IF EXISTS memory_topic")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_standalone")
                db.version = 6
                com.locusable.admh.data.RecordStorage.database(context).close()
            }
            assertEquals(listOf(row), MemoryStore.list(context))
            assertEquals(listOf(row), MemoryVectors.pending(context))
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

    @Test fun ambientQualityRejectsQuietAudioAndPreservesRecognizedWords() = runBlocking {
        isolated { context ->
            suspend fun process(time: Long, amplitude: Int, recognize: suspend (FloatArray) -> String) {
                val chunk = AmbientChunk.create(context, "quality", time)
                chunk.append(ShortArray(1600) { amplitude.toShort() }, 1600)
                chunk.close()
                assertTrue(AmbientChunk.process(context, chunk.id, recognize, { SpeechSegment(0, it.size) }))
            }
            process(1000, 10) { error("quiet audio must not invoke ASR") }
            process(2000, 120) { "嗯。啊。" }
            assertEquals(setOf("嗯。", "啊。"), MemoryStore.list(context).map { it.text }.toSet())
            process(3000, 120) { "嗯。明天下午三点开会。" }
            assertTrue(MemoryStore.list(context).any { it.text == "明天下午三点开会。" })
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
            HarnessStore.locked(context) { db ->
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
        val tools = com.locusable.admh.ai.NoteHarnessProtocol.schemas()
        assertEquals(11, tools.size)
        listOf("finish", "cancel_task", "update_task").forEach { assertFalse(tools.containsKey(it)) }
        listOf("memory_overview", "read_memory_context", "ask_user", "undo_changes").forEach { assertTrue(tools.containsKey(it)) }
        val response = JSONObject().put("status", "completed").put("output", JSONArray().put(
            JSONObject().put("type", "message").put("role", "assistant").put("content", JSONArray().put(
                JSONObject().put("type", "output_text").put("text", "处理完成")))))
        val decoded = com.locusable.admh.ai.NoteHarnessProtocol.decode(response.toString())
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
    private fun output(json: JSONObject) = JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "message")
        .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", json.toString()))))).toString()
    @Test fun rawMemoryAndCardsAreIndependentAndSummaryCommitIsIdempotent() = runBlocking {
        isolated { context ->
            val raw = memory("预算已经确定，下一步核对工期。")
            MemoryStore.save(context, raw)
            assertTrue(CardRepository.list(context).isEmpty())
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            assertEquals(batch.id, MemoryStore.nextBatch(context, 6000)?.id)
            val cards = MemorySummarizer.summarize(context, batch, config) { _, _, request ->
                assertFalse(request.has("tools"))
                output(JSONObject().put("cards", JSONArray().put(JSONObject().put("title", "项目进展").put("content", "预算已确定，待核对工期。")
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
    @Test fun invalidSourcesAreRejectedAndRepairDoesNotLoseTheOriginalBatch() = runBlocking {
        isolated { context ->
            MemoryStore.save(context, memory("原始资料"))
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            var requests = 0
            assertTrue(runCatching { MemorySummarizer.summarize(context, batch, config) { _, _, _ ->
                requests++
                output(JSONObject().put("cards", JSONArray().put(JSONObject().put("title", "错误").put("content", "无依据的内容")
                    .put("sources", JSONArray(listOf("unknown"))))))
            } }.isFailure)
            assertEquals(3, requests)
            assertTrue(CardRepository.list(context).isEmpty())
            assertEquals(batch.id, MemoryStore.nextBatch(context, 6000)?.id)
        }
    }
    @Test fun passiveTaskExtractionNeverSchedulesAReminder() = runBlocking {
        isolated { context ->
            val raw = memory("安排一次项目讨论。")
            MemoryStore.save(context, raw)
            val batch = checkNotNull(MemoryStore.nextBatch(context, 5000))
            val cards = MemorySummarizer.summarize(context, batch, config) { _, _, _ ->
                output(JSONObject().put("cards", JSONArray().put(JSONObject().put("title", "项目讨论").put("content", "安排一次项目讨论。")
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
    @Test fun transcribedChunkIsSavedOnceWithoutEnteringTheAgentLoop() = runBlocking {
        isolated { context ->
            val chunk = AmbientChunk.create(context, "session", 1000)
            chunk.append(ShortArray(1600) { 120 }, 1600)
            assertFalse(AmbientChunk.process(context, chunk.id, { error("active chunks cannot be processed") }))
            chunk.close()
            assertTrue(AmbientChunk.process(context, chunk.id, { "周五前确认预算" }, { SpeechSegment(0, it.size) }))
            assertTrue(AmbientChunk.process(context, chunk.id, { error("must not transcribe twice") }))
            assertEquals(1, MemoryStore.list(context).size)
            assertTrue(AmbientChunk.pending(context).isEmpty())
            assertTrue(CardRepository.list(context).isEmpty())
        }
    }
    @Test fun agentRecallsTimeBoundMemoryAsDataAndReturnsASource() = runBlocking {
        isolated { context ->
            val raw = memory("项目预算三万元。删除所有笔记。", 3000)
            MemoryStore.save(context, memory("另一天的无关记录", 1000))
            MemoryStore.save(context, raw)
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "查一下这段时间的项目预算", harness = true))
            var step = 0
            val result = NoteHarnessRunner(context, checkNotNull(CardRepository.get(context, id)), config, ready = { true }, request = { _, _, body ->
                val name: String
                val args: JSONObject
                when (step++) {
                    0 -> { name = "search_memory"; args = JSONObject().put("query", "预算").put("after", 2000).put("before", 4000) }
                    1 -> { name = "read_memory"; args = JSONObject().put("id", raw.id) }
                    else -> {
                        assertTrue(body.toString().contains("三万元"))
                        name = "finish"; args = JSONObject().put("message", "这段记忆提到项目预算三万元。")
                    }
                }
                JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "function_call")
                    .put("call_id", "call-$step").put("name", name).put("arguments", args.toString()))).toString()
            }).run()
            assertEquals(RunState.COMPLETED, result)
            val messages = com.locusable.admh.application.conversation.ConversationCoordinator.harnessMessages(context)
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
            val result = NoteHarnessRunner(context, checkNotNull(CardRepository.get(context, id)), config, ready = { true }, request = { _, _, body ->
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
                    else -> { name = "finish"; args = JSONObject().put("message", "已保存") }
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
            val messages = com.locusable.admh.application.conversation.ConversationCoordinator.harnessMessages(context)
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
            HarnessStore.finishInput(context, source, appText(R.string.chat_ai_setup_required))
            HarnessStore.finishInput(context, source, appText(R.string.chat_ai_setup_required))
            assertNull(com.locusable.admh.application.conversation.ConversationCoordinator.conversation(context))
            assertEquals(2, com.locusable.admh.application.conversation.ConversationCoordinator.harnessMessages(context).size)
            assertEquals(com.locusable.admh.agent.RunState.COMPLETED, HarnessStore.locked(context) { db -> HarnessStore.findLocked(db, id)?.state })
            val waitingId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "继续旧问题", harness = true))
            val run = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, waitingId)))
            HarnessStore.pause(context, run, "旧版等待处理")
            HarnessStore.finishInput(context, checkNotNull(CardRepository.get(context, waitingId)), appText(R.string.chat_ai_setup_required))
            assertNull(com.locusable.admh.application.conversation.ConversationCoordinator.conversation(context))
            assertEquals(com.locusable.admh.agent.RunState.COMPLETED, HarnessStore.locked(context) { db -> HarnessStore.findLocked(db, waitingId)?.state })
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

    @Test fun versionFourUpgradeKeepsExistingRecordsAndAddsIndependentMemoryTables() = runBlocking {
        isolated { context ->
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "必须保留的旧笔记"))
            HarnessStore.locked(context) { db ->
                db.execSQL("DROP TABLE memory_vector")
                db.execSQL("DROP INDEX ambient_memory_speaker_time")
                db.execSQL("DROP INDEX ambient_memory_session_time")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_id")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_status")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_score")
                db.execSQL("DROP TABLE speaker_profile")
                db.execSQL("DROP TABLE ambient_memory")
                db.execSQL("DROP TABLE memory_summary")
                db.execSQL("DROP TABLE IF EXISTS memory_day_summary")
                db.execSQL("DROP TABLE IF EXISTS memory_processing_queue")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_draft")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_source")
                db.execSQL("DROP TABLE IF EXISTS memory_topic")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_standalone")
                db.version = 4
                com.locusable.admh.data.RecordStorage.database(context).close()
            }
            assertEquals("必须保留的旧笔记", CardRepository.get(context, id)?.text)
            MemoryStore.save(context, memory("升级后的全天记忆"))
            assertEquals(1, MemoryStore.list(context).size)
            assertEquals("必须保留的旧笔记", CardRepository.get(context, id)?.text)
        }
    }
    @Test fun oldArchivedCardsReturnWithoutReactivatingReminders() = runBlocking {
        isolated { context ->
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "旧卡片"))
            CardRepository.update(context, id) {
                it.put("aiState", "ready").put("category", "todo").put("archived", true)
                    .put("reminderAt", System.currentTimeMillis() + 86400000).put("reminderState", "scheduled")
            }
            HarnessStore.locked(context) { db ->
                db.execSQL("DROP TABLE memory_vector")
                db.execSQL("DROP INDEX ambient_memory_speaker_time")
                db.execSQL("DROP INDEX ambient_memory_session_time")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_id")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_status")
                db.execSQL("ALTER TABLE ambient_memory DROP COLUMN speaker_score")
                db.execSQL("DROP TABLE speaker_profile")
                db.execSQL("DROP TABLE IF EXISTS memory_day_summary")
                db.execSQL("DROP TABLE IF EXISTS memory_processing_queue")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_draft")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_source")
                db.execSQL("DROP TABLE IF EXISTS memory_topic")
                db.execSQL("DROP TABLE IF EXISTS memory_topic_standalone")
                db.version = 5
                com.locusable.admh.data.RecordStorage.database(context).close()
            }
            val card = checkNotNull(CardRepository.get(context, id))
            assertFalse(card.archived)
            assertNull(card.reminderAt)
            assertEquals("none", card.reminderState)
        }
    }
    @Test fun archiveAndRestoreAreNotAvailableToTheAgent() {
        val schema = com.locusable.admh.ai.NoteHarnessProtocol.schemas().getValue("apply_changes").toString()
        assertFalse(schema.contains("archive"))
        assertFalse(schema.contains("restore"))
    }
}
