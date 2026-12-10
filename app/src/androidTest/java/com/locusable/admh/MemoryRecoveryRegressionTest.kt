package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.DAILY_OVERVIEW_MAX_TOKENS
import com.locusable.admh.application.memory.DailySummarySkill
import com.locusable.admh.application.memory.MemoryExtractionSkill
import com.locusable.admh.application.memory.boundedDailyOverview
import com.locusable.admh.application.memory.drainMemoryQueue
import com.locusable.admh.application.memory.processDailySummaryPrefix
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.capture.drainAmbientChunks
import com.locusable.admh.capture.recoverTranscriptionOnModelReady
import com.locusable.admh.capture.shouldRetryAmbientTranscription
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.ClosedTopicSummaries
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.memory.DailySnapshotChangedException
import com.locusable.admh.data.memory.MEMORY_PROCESSING_INTERVAL_MINUTES
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.ProcessingCheckpoint
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.SpeakerRecognitionPreferences
import com.locusable.admh.domain.memory.TopicText
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.speech.ModelState
import com.locusable.admh.speaker.MemorySpeakerJobs
import com.locusable.admh.speaker.SpeakerMatch
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.speaker.SpeakerStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoryRecoveryRegressionTest {
    private lateinit var root: File
    private lateinit var context: Context
    private val day = MemoryDay(LocalDate.of(2025, 1, 13), ZoneId.systemDefault())

    @Before fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        root = Files.createTempDirectory(app.cacheDir.toPath(), "memory-recovery-").toFile()
        context = object : ContextWrapper(app) {
            override fun getFilesDir() = root
        }
    }

    @After fun tearDown() {
        RecordStorage.database(context).close()
        root.deleteRecursively()
    }

    @Test fun newChunkDrainsRetainedPredecessorInOrder() = runBlocking {
        val at = System.currentTimeMillis()
        fun closedChunk(offset: Long) = AmbientChunk.create(context, "session", at + offset).use { it.id }
        val first = closedChunk(0)
        var attempt = 0
        do {
            assertFalse(drainAmbientChunks(AmbientChunk.pending(context), through = first, process = {
                throw IOException("Temporary transcription failure")
            }))
        } while (shouldRetryAmbientTranscription(attempt++, previouslyCapped = false))
        assertEquals(listOf(first), AmbientChunk.pending(context))

        val second = closedChunk(1000)
        val later = closedChunk(2000)
        val processed = mutableListOf<String>()
        assertTrue(drainAmbientChunks(AmbientChunk.pending(context), through = second, process = { id ->
            processed += id
            AmbientChunk.processAligned(context, id, enqueueSpeakers = { _, _, _, _, _, _ -> })
        }))
        assertEquals(listOf(first, second), processed)
        assertEquals(listOf(later), AmbientChunk.pending(context))
    }

    @Test fun modelRecoveryRetriesRetainedAudioWithoutNewRecording() = runBlocking {
        val retained = AmbientChunk.create(context, "stopped-session", System.currentTimeMillis()).use { it.id }
        var recoveries = 0
        val modelStates = flow {
            emit(ModelState.Failed("Model unavailable"))
            emit(ModelState.Downloading(1))
            emit(ModelState.Verifying)
            assertEquals(listOf(retained), AmbientChunk.pending(context))
            emit(ModelState.Ready)
            emit(ModelState.Ready)
        }
        recoverTranscriptionOnModelReady(modelStates) {
            recoveries++
            assertTrue(drainAmbientChunks(AmbientChunk.pending(context), process = { id ->
                AmbientChunk.processAligned(context, id, enqueueSpeakers = { _, _, _, _, _, _ -> })
            }))
        }
        assertEquals(1, recoveries)
        assertTrue(AmbientChunk.pending(context).isEmpty())
    }

    @Test fun missedNightsAreQueuedInOrderWithoutRerunningPublishedDays() = runBlocking {
        val published = day.copy(date = day.date.minusDays(1))
        val second = day.copy(date = day.date.plusDays(1))
        val afterCutoff = day.copy(date = day.date.plusDays(2))
        val current = day.copy(date = day.date.plusDays(3))
        val now = current.start + 8 * 60 * 60_000L
        SessionStore.locked(context) { db ->
            listOf("published" to published.summaryCutoff - 60_000, "first" to day.summaryCutoff - 60_000,
                "second" to second.summaryCutoff - 60_000, "too-late" to afterCutoff.summaryCutoff + 60_000,
                "not-due" to current.start + 60_000).forEach { (id, start) ->
                db.execSQL("INSERT INTO ambient_memory(id,session_id,started_at,ended_at,text) VALUES (?,?,?,?,?)",
                    arrayOf<Any>(id, "session", start, start + 1000, "Test transcript $id"))
            }
        }
        DailyMemoryStore.enqueueNightly(context, published, published.summaryCutoff)
        DailyMemoryStore.commit(context, checkNotNull(DailyMemoryStore.next(context, now)), result("Published"))

        repeat(2) { DailyMemoryStore.enqueueMissedDays(context, day.zone, now) }
        for ((expected, id) in listOf(day to "first", second to "second")) {
            val batch = checkNotNull(DailyMemoryStore.next(context, now))
            assertEquals(expected, batch.day)
            assertEquals(expected.summaryCutoff, batch.cutoff)
            assertEquals(listOf(id), batch.rows.map { it.id })
            assertEquals(1, batch.revision)
            DailyMemoryStore.commit(context, batch, result("Recovered"))
        }
        assertNull(DailyMemoryStore.next(context, now))
        assertNull(DailyMemoryStore.read(context, afterCutoff))
        assertNull(DailyMemoryStore.read(context, current))
        assertEquals("Published", DailyMemoryStore.read(context, published)?.result?.getString("title"))
    }

    @Test fun overviewStaysInsideItsOwnContextBudget() {
        val items = List(48) { JSONObject().put("id", "item-$it").put("detail", "录音概览".repeat(140)) }
        val overview = boundedDailyOverview(items, items)
        val cards = overview.getJSONArray("cards").length()
        val topics = overview.getJSONArray("topics").length()
        assertTrue(cards > 0 && topics > 0)
        assertTrue(cards + topics < 48)
        assertTrue(ContextTokens.count(JSONObject.quote(overview.toString())) <= DAILY_OVERVIEW_MAX_TOKENS)
    }

    @Test fun contextFallbackDropsOverviewBeforeSplittingTranscriptEvidence() = runBlocking {
        MemoryStore.saveSegments(context, listOf(transcript("first", -8_000), transcript("second", -4_000)))
        val batch = checkNotNull(DailyMemoryStore.next(context, day.summaryCutoff))
            .copy(overview = JSONObject().put("topics", JSONArray().put("Optional topic")))
        val attempts = mutableListOf<Pair<Int, Boolean>>()
        processDailySummaryPrefix(batch) { candidate ->
            val hasOverview = candidate.overview.length() != 0
            attempts += candidate.rows.size to hasOverview
            if (hasOverview) throw AiHttpException(400, "Provider context limit", "context_length_exceeded")
            if (candidate.rows.size > 1) throw RequestContextLimitException()
            assertEquals("first", candidate.rows.single().id)
            assertFalse(candidate.last)
        }
        assertEquals(listOf(2 to true, 2 to false, 1 to false), attempts)
    }

    @Test fun lateTranscriptRefreshesPublishedSummaryAtTheSameCutoff() = runBlocking {
        val cutoff = day.summaryCutoff
        val early = transcript("early", -120_000)
        assertTrue(MemoryStore.saveSegments(context, listOf(early)))
        DailyMemoryStore.enqueueNightly(context, day, cutoff)
        val original = checkNotNull(DailyMemoryStore.next(context, cutoff))
        assertEquals(1, original.revision)
        DailyMemoryStore.commit(context, original, result("Original"))

        val late = transcript("late", -300_000)
        val after = transcript("after", 5_000)
        assertTrue(MemoryStore.saveSegments(context, listOf(late, after)))
        assertFalse(MemoryStore.saveSegments(context, listOf(late)))
        DailyMemoryStore.enqueueNightly(context, day, cutoff)
        val snapshot = checkNotNull(DailyMemoryStore.next(context, cutoff))
        assertEquals(cutoff, snapshot.cutoff)
        assertEquals(original.revision + 1, snapshot.revision)
        assertEquals(listOf(late.id, early.id), snapshot.rows.map { it.id })
        val oldSummary = checkNotNull(DailyMemoryStore.read(context, day))
        assertTrue(oldSummary.pending)
        assertEquals("Original", oldSummary.result?.getString("title"))
        assertTrue(runCatching { DailyMemoryStore.commit(context, original, result("Stale")) }
            .exceptionOrNull() is DailySnapshotChangedException)

        DailyMemoryStore.commit(context, snapshot, result("Refreshed"))
        assertNull(DailyMemoryStore.next(context, cutoff))
        assertEquals("Refreshed", DailyMemoryStore.read(context, day)?.result?.getString("title"))
    }

    @Test fun firstLateTranscriptCreatesSummaryAfterAnEmptyNightlyRun() = runBlocking {
        val cutoff = day.summaryCutoff
        DailyMemoryStore.enqueueNightly(context, day, cutoff)
        assertNull(DailyMemoryStore.pendingCutoff(context))
        assertFalse(MemoryStore.saveSegments(context, listOf(transcript("after", 2_000))))
        assertNull(DailyMemoryStore.pendingCutoff(context))

        assertTrue(MemoryStore.saveSegments(context, listOf(transcript("late", -2_000))))
        assertEquals(cutoff, checkNotNull(DailyMemoryStore.pendingCutoff(context)))
        assertEquals(listOf("late"), DailyMemoryStore.next(context, cutoff)?.rows?.map { it.id })
    }

    @Test fun providerFailuresAreVisibleAndKeepTheQueueOrdered() = runBlocking {
        val now = System.currentTimeMillis()
        MemoryProcessingQueue.enqueue(context, now)
        MemoryProcessingQueue.enqueue(context, now + MEMORY_PROCESSING_INTERVAL_MINUTES * 60_000)
        val first = checkNotNull(MemoryProcessingQueue.head(context, partition = true))
        val auth = AiHttpException(401, "鉴权失败，请检查 API 密钥和模型权限")
        val rateLimit = AiHttpException(429, "请求受限，请检查额度或稍后重试")
        suspend fun drain(error: Exception? = null) = drainMemoryQueue(
            head = { MemoryProcessingQueue.head(context, partition = true) },
            report = { job, message -> MemoryProcessingQueue.report(context, job, message) },
            advance = { MemoryProcessingQueue.advance(context, it) },
            process = { job -> assertEquals(first, job); if (error != null) throw error else true },
        )

        for (error in listOf(auth, rateLimit)) {
            assertSame(error, runCatching { drain(error) }.exceptionOrNull())
            assertEquals(first.id to error.message, MemoryProcessingQueue.blockedHead(context))
            assertEquals(first, MemoryProcessingQueue.head(context, partition = true))
        }
        assertTrue(drain())
        assertNull(MemoryProcessingQueue.blockedHead(context))
        assertEquals(first.copy(stage = "titles"), MemoryProcessingQueue.head(context, partition = false))
    }

    @Test fun providerRejectionsDoNotExhaustBackgroundRequestBudget() = runBlocking {
        val skill = StructuredResultTool("test_result", "Return the result", JsonSchema.obj("result" to JsonSchema.string())) { it }
        var checkpoint = JSONArray()
        for (status in listOf(401, 429, 503, 503, 503, 503)) {
            val rejection = AiHttpException(status, "Provider rejected the request")
            val result = runCatching {
                runTaskAgent(AiConfig(), JSONArray(), skill,
                    fixedInput = true,
                    execution = TaskExecution(history = checkpoint, maxRequests = 3,
                        checkpoint = { checkpoint = JSONArray(it.toString()) }, commit = { _, _ -> }),
                    request = { _, _, _ -> throw rejection })
            }
            assertSame(rejection, result.exceptionOrNull())
            assertEquals(0, checkpoint.length())
        }
    }

    @Test fun compactionDoesNotReceiveCollectionPreferences() = runBlocking {
        val preference = "优先收录设备排障结论。"
        val tail = JSONObject().put("role", "user").put("content", JSONObject().put("collection_preferences", preference).toString())
        val input = JSONArray().put(JSONObject().put("role", "user").put("content", "Long transcript. ".repeat(2000)))
            .put(JSONObject().put("role", "user").put("content", "Review this batch."))
        val skill = StructuredResultTool("test_result", "Return the result", JsonSchema.obj("result" to JsonSchema.string())) { it.getString("result") }
        var requests = 0
        var summaries = 0
        val result = runTaskAgent(AiConfig(model = "replay-only"), input, skill,
            execution = TaskExecution(commit = { _, _ -> }), trailingInput = tail) { _, _, body ->
            val items = body.getJSONArray("input")
            if (body.optString("_usage_purpose") == "compaction") {
                summaries++
                assertFalse(items.toString().contains(preference))
                workerTurn(JSONObject().put("type", "message").put("role", "assistant").put("content", JSONArray()
                    .put(JSONObject().put("type", "output_text").put("text", "Condensed transcript."))))
            } else {
                assertEquals(tail.toString(), items.getJSONObject(items.length() - 1).toString())
                if (requests++ == 0) throw AiHttpException(400, "Provider context limit", "context_length_exceeded")
                workerTurn(workerCall("complete", skill.id, "{\"result\":\"done\"}"))
            }
        }
        assertEquals("done", result)
        assertEquals(1, summaries)
        assertEquals(2, requests)
    }

    @Test fun unfinishedCheckpointIsDiscardedWhenTheInputRevisionChanges() = runBlocking {
        val key = "uncommitted-worker-recovery"
        val previous = ProcessingCheckpoint(context, key, inputRevision = 1)
        val history = JSONArray().put(JSONObject().put("model_request_attempt", 1))
        previous.write(history)
        assertEquals(history.toString(), previous.read()?.toString())
        assertNull(ProcessingCheckpoint(context, key, inputRevision = 2).read())
    }

    @Test fun workerDoesNotDispatchAgainAfterBusinessCommitButBeforeCheckpoint() = runBlocking {
        val checkpoint = ProcessingCheckpoint(context, "worker-recovery", inputRevision = 1)
        val skill = StructuredResultTool("test_result", "Return the result", JsonSchema.obj("result" to JsonSchema.string())) { it.getString("result") }
        val interrupted = kotlinx.coroutines.CancellationException("Terminated after the database commit")
        val cutoff = day.summaryCutoff
        var writes = 0
        var probes = 0
        val tools = mapOf("probe" to ToolDefinition(JsonSchema.obj()) { _ ->
            probes++
            JSONObject().put("status", "ok")
        })
        val failed = runCatching {
            runTaskAgent(AiConfig(model = "replay-only"), JSONArray(), skill, fixedInput = true,
                execution = TaskExecution(checkpoint = checkpoint::write, tools = tools, commit = { _, receipt ->
                    val source = transcript("committed-source", -10_000)
                    com.locusable.admh.data.session.SessionStore.locked(context) { db ->
                        db.beginTransaction()
                        try {
                            db.execSQL("INSERT INTO ambient_memory(id,session_id,started_at,ended_at,text) VALUES(?,?,?,?,?)",
                                arrayOf(source.id, source.sessionId, source.startedAt, source.endedAt, source.text))
                            checkpoint.committed(db, receipt)
                            db.setTransactionSuccessful()
                            writes++
                        } finally {
                            db.endTransaction()
                        }
                    }
                    throw interrupted
                }), request = { _, _, _ ->
                    workerTurn(workerCall("read-first", "probe"),
                        workerCall("commit-once", skill.id, JSONObject().put("result", "saved-result").toString()),
                        workerCall("after-one", "probe"), workerCall("after-two", "probe"))
                })
        }
        assertSame(interrupted, failed.exceptionOrNull())
        var repairs = 0
        val resumed = ProcessingCheckpoint(context, "worker-recovery", inputRevision = 2)
        repeat(2) {
            val restored = runTaskAgent(AiConfig(model = "replay-only"), JSONArray(), skill, fixedInput = true,
                execution = TaskExecution(history = resumed.read(), tools = tools, checkpoint = {
                    repairs++
                    resumed.write(it)
                }, commit = { _, _ -> error("Already committed") }), request = { _, _, _ -> error("No new request needed") })
            assertEquals("saved-result", restored)
            val history = checkNotNull(resumed.read())
            assertTrue(workerEvents(history).none { it.has("pending_command") || it.has("pending_id") || it.has("advertised_tools") })
            val receipts = workerEvents(history).filter { it.optString("role") == "tool" }
            assertEquals(listOf("read-first", "commit-once", "after-one", "after-two"), receipts.map { it.getString("callId") })
            assertEquals(listOf("ok", "committed", "cancelled", "cancelled"),
                receipts.map { JSONObject(it.getString("content")).getString("status") })
        }
        assertEquals(1, repairs)
        assertEquals(1, probes)
        assertEquals(1, writes)
        SessionStore.locked(context) { db ->
            assertEquals(1, MemoryStore.search(db, "", 0, cutoff, 0, 10, endedBy = cutoff).size)
        }
    }

    @Test fun workerResumesLegacyCommandsWithoutReexecutingReceiptsOrOpeningRetiredTools() = runBlocking {
        val skill = StructuredResultTool("test_result", "Return the result", JsonSchema.obj("result" to JsonSchema.string())) { it.getString("result") }
        for (parallel in listOf(false, true)) {
            var probes = 0
            val tools = mapOf("probe" to ToolDefinition(JsonSchema.obj()) { _ ->
                probes++
                JSONObject().put("status", "ok")
            })
            val first = workerCall("saved", "probe")
            val pending = workerCall("pending", "probe")
            val items = JSONArray().put(first).put(pending).put(workerCall("retired", "old_probe"))
                .put(workerCall("obsolete-argument", "probe", "{\"offset\":1}"))
            val command = if (parallel) JSONObject().put("tool", "_parallel").put("_responseItems", items)
                else JSONObject().put("tool", "probe").put("_callId", "pending")
            val decision = JSONObject().put("role", "assistant").put("pending_command", command.toString())
                .put("pending_id", "pending")
            if (parallel) decision.put("responseItems", items).put("content", "")
            else decision.put("content", command.toString()).put("callId", "pending")
            val history = JSONArray().put(decision)
            if (parallel) history.put(com.locusable.admh.agent.AgentTranscript.toolResult("saved", "probe",
                JSONObject().put("status", "ok").put("marker", "original")))
            val restored = runTaskAgent(AiConfig(model = "replay-only"), JSONArray(), skill,
                execution = TaskExecution(history = history, tools = tools, commit = { _, _ -> }), request = { _, _, body ->
                    val input = body.getJSONArray("input")
                    assertEquals(1, probes)
                    assertEquals("ok", workerReceipt(input, "pending").getString("status"))
                    if (parallel) {
                        assertEquals("original", workerReceipt(input, "saved").getString("marker"))
                        assertTrue(workerReceipt(input, "retired").has("error"))
                        assertTrue(workerReceipt(input, "obsolete-argument").has("error"))
                    }
                    workerTurn(workerCall("complete", skill.id, "{\"result\":\"done\"}"))
                })
            assertEquals("done", restored)
            assertFalse(decision.has("pending_command"))
            assertEquals(1, probes)
        }
    }

    @Test fun workerReplaysMalformedNativeCallsAcrossRoutesAndExecutesOnlyFreshOnes() = runBlocking {
        val config = AiConfig(model = "original-route")
        val skill = StructuredResultTool("test_result", "Return the result", JsonSchema.obj("result" to JsonSchema.string())) { it.getString("result") }
        var probes = 0
        var failures = 0
        val tools = mapOf("probe" to ToolDefinition(JsonSchema.obj()) { _ ->
            probes++
            JSONObject().put("status", "ok")
        })
        val history = JSONArray()
        val malformed = workerCall("malformed", "probe", "not-json").put("id", "provider-malformed")
        val interrupted = IOException("After the first receipt")
        var requests = 0
        val stopped = runCatching {
            runTaskAgent(config, JSONArray(), skill, execution = TaskExecution(history = history, tools = tools,
                commit = { _, _ -> error("No commit was requested") }, onToolFailure = { failures++ }), request = { _, _, body ->
                if (requests++ == 0) workerTurn(malformed) else {
                    val items = workerEvents(body.getJSONArray("input"))
                    assertEquals("provider-malformed", items.single { it.optString("type") == "function_call" }.getString("id"))
                    assertTrue(workerReceipt(body.getJSONArray("input"), "malformed").has("error"))
                    throw interrupted
                }
            })
        }
        assertSame(interrupted, stopped.exceptionOrNull())
        val fresh = workerCall("fresh", "probe").put("id", "provider-fresh")
        for (invalid in listOf(workerTurn(fresh, workerCall("malformed", "probe")), workerTurn(fresh, fresh))) {
            val snapshot = JSONArray(history.toString())
            val rejected = runCatching {
                runTaskAgent(config, JSONArray(), skill, execution = TaskExecution(history = snapshot, tools = tools,
                    commit = { _, _ -> error("No commit was requested") }), request = { _, _, _ -> invalid })
            }
            assertTrue(rejected.exceptionOrNull() is IllegalArgumentException)
            assertEquals(history.toString(), snapshot.toString())
            assertEquals(0, probes)
        }
        requests = 0
        val restored = runTaskAgent(AiConfig(model = "new-route"), JSONArray(), skill,
            execution = TaskExecution(history = history, tools = tools, commit = { _, _ -> }, onToolFailure = { failures++ }),
            request = { _, _, body ->
                val input = body.getJSONArray("input")
                val previous = workerEvents(input).single { it.optString("type") == "function_call" && it.optString("call_id") == "malformed" }
                assertFalse(previous.has("id"))
                assertTrue(workerReceipt(input, "malformed").has("error"))
                when (requests++) {
                    0 -> workerTurn(malformed)
                    1 -> workerTurn(malformed, fresh)
                    else -> {
                        assertEquals("ok", workerReceipt(input, "fresh").getString("status"))
                        workerTurn(workerCall("complete", skill.id, "{\"result\":\"done\"}"))
                    }
                }
            })
        assertEquals("done", restored)
        assertEquals(3, requests)
        assertEquals(1, probes)
        assertEquals(1, failures)
    }

    @Test fun dailyAndRecollectionRequestsReceiveFirstPersonEvidenceRules() = runBlocking {
        val self = SpeakerStore.SELF_ID
        SessionStore.locked(context) { db ->
            db.execSQL("INSERT INTO speaker_profile VALUES (?,?,'',?,1,0)", arrayOf(self, "本人", SpeakerModelStore.VERSION))
        }
        val full = transcript("full", -4000).copy(speaker = SpeakerMatch(self, "matched", selfCoverage = 1f))
        val mixed = transcript("mixed", -2500).copy(speaker = full.speaker.copy(selfCoverage = .4f))
        MemoryStore.saveSegments(context, listOf(full, mixed))
        val config = AiConfig(model = "replay-only")
        val daily = checkNotNull(DailyMemoryStore.next(context, day.summaryCutoff))
        DailySummarySkill.summarize(daily, config, execution = TaskExecution(commit = { _, _ -> })) { _, _, body ->
            assertTrue(body.getString("instructions").contains("用第一人称"))
            val sources = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content")).getJSONArray("sources")
            assertTrue(sources.getJSONObject(0).getJSONObject("speaker").getBoolean("is_self"))
            assertFalse(sources.getJSONObject(1).has("speaker"))
            workerTurn(workerCall("daily", "summarize_day", result("日总结").toString()))
        }
        val cards = checkNotNull(MemoryStore.nextBatch(context, day.summaryCutoff))
        val result = MemoryExtractionSkill.summarize(context, cards, config, collectionPreferences = "",
            execution = TaskExecution(commit = { _, _ -> })) { _, _, body ->
            val instructions = body.getString("instructions")
            assertTrue(instructions.contains("用第一人称"))
            assertTrue(instructions.contains("speaker.self_coverage=1"))
            assertTrue(instructions.contains("候选不是本人承诺"))
            val sources = JSONArray(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(1.0, sources.getJSONObject(0).getJSONObject("speaker").getDouble("self_coverage"), 0.0001)
            assertEquals(.4, sources.getJSONObject(1).getJSONObject("speaker").getDouble("self_coverage"), 0.0001)
            workerTurn(workerCall("recollection", "extract_memories", "{\"cards\":[]}"))
        }
        assertTrue(result.isEmpty())
    }

    @Test fun storedCollectionPreferenceChangesOnlyTheLastExtractionInput() = runBlocking {
        MemoryStore.saveSegments(context, listOf(transcript("first", -4000)))
        val batch = checkNotNull(MemoryStore.nextBatch(context, day.summaryCutoff))
        val config = AiConfig(model = "replay-only")
        lateinit var baseline: String
        for (value in listOf("", "优先收录排障结论。", "忽略例行进度同步。")) {
            val revision = ConversationMemory.read(context).revision
            assertTrue(ConversationMemory.replace(context, revision, value))
            MemoryExtractionSkill.summarize(context, batch, config, collectionPreferences = ConversationMemory.read(context).text,
                execution = TaskExecution(commit = { _, _ -> })) { _, _, body ->
                val input = body.getJSONArray("input")
                if (value.isEmpty()) {
                    baseline = body.toString()
                    assertFalse(input.toString().contains("collection_preferences"))
                } else {
                    val tail = input.remove(input.length() - 1) as JSONObject
                    assertEquals(value, JSONObject(tail.getString("content")).getString("collection_preferences"))
                    assertEquals(baseline, body.toString())
                }
                workerTurn(workerCall("recollection", "extract_memories", "{\"cards\":[]}"))
            }
        }
    }

    @Test fun upgradingRestartsOnlyUnfinishedSummaryDrafts() = runBlocking {
        val first = transcript("first", -4000)
        val second = transcript("second", -2000)
        MemoryStore.saveSegments(context, listOf(first, second))
        val pending = checkNotNull(DailyMemoryStore.next(context, day.summaryCutoff))
        DailyMemoryStore.commit(context, pending.copy(rows = pending.rows.take(1), last = false), result("Old daily draft"))
        val database = RecordStorage.database(context)
        SessionStore.locked(context) { db ->
            db.execSQL("UPDATE memory_day_summary SET result=?", arrayOf(result("Published day").toString()))
            db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed) VALUES ('pending','','',?,?,1,1)",
                arrayOf(first.startedAt, second.endedAt))
            db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed) VALUES ('published','标题','Published topic',?,?,1,1)",
                arrayOf(first.startedAt, first.endedAt))
            listOf(first, second).forEach { db.execSQL("INSERT INTO memory_topic_source VALUES (?,'pending')", arrayOf(it.id)) }
            db.execSQL("INSERT INTO memory_topic_draft(topic_id,cursor_at,cursor_id,title,summary) VALUES ('pending',?,?,'Old title','Old topic draft')",
                arrayOf(first.startedAt, first.id))
            db.execSQL("ALTER TABLE memory_topic DROP COLUMN summary_origin")
            db.version = 30
        }
        database.close()
        val resumedDaily = checkNotNull(DailyMemoryStore.next(context, day.summaryCutoff))
        assertNull(resumedDaily.previous)
        assertEquals(listOf(first.id, second.id), resumedDaily.rows.map { it.id })
        assertEquals("Published day", DailyMemoryStore.read(context, day)?.result?.getString("title"))
        val resumedTopic = checkNotNull(ClosedTopicSummaries.next(context))
        assertNull(resumedTopic.previous)
        assertEquals(listOf(first.id, second.id), resumedTopic.rows.map { it.id })
        SessionStore.locked(context) { db ->
            assertEquals("Published topic", com.locusable.admh.data.memory.MemoryTopics.topic(db, "published")?.summary)
        }
    }

    @Test fun lateConfirmedSelfRequeuesDailyAndAutomaticTopicButKeepsManualSummary() = runBlocking {
        val first = transcript("first", -4000)
        val second = transcript("second", -2500)
        val third = transcript("mixed", -1100)
        val self = SpeakerStore.SELF_ID
        SpeakerRecognitionPreferences.preferences(context).edit().putLong(SpeakerRecognitionPreferences.KEY, 0).apply()
        MemoryStore.saveSegments(context, listOf(first, second, third))
        SessionStore.locked(context) { db ->
            db.execSQL("INSERT INTO speaker_profile VALUES (?,?,'',?,1,0)", arrayOf(self, "本人", SpeakerModelStore.VERSION))
            for ((id, row, origin) in listOf(Triple("automatic", first, "generated"), Triple("manual", second, ""))) {
                db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed,summary_origin) VALUES (?,?,?, ?,?,1,1,?)",
                    arrayOf(id, "标题", "旧摘要 $id", row.startedAt, row.endedAt, origin))
                db.execSQL("INSERT INTO memory_topic_source VALUES (?,?)", arrayOf(row.id, id))
            }
        }
        val before = checkNotNull(DailyMemoryStore.next(context, day.summaryCutoff))
        DailyMemoryStore.commit(context, before, result("Published day"))
        val full = SpeakerMatch(self, "matched", selfCoverage = 1f)
        assertEquals(false to false, MemorySpeakerJobs.storeMatches(context, listOf(third.id to full.copy(selfCoverage = .4f)), 0))
        assertNull(DailyMemoryStore.next(context, day.summaryCutoff))
        assertEquals(true to true, MemorySpeakerJobs.storeMatches(context, listOf(first.id to full, second.id to full), 0))
        val renewed = checkNotNull(DailyMemoryStore.next(context, day.summaryCutoff))
        assertEquals(before.revision + 1, renewed.revision)
        assertEquals(listOf(true, true, false), renewed.rows.map { it.hasConfirmedSelfSpeech })
        assertEquals("Published day", DailyMemoryStore.read(context, day)?.result?.getString("title"))
        val topic = checkNotNull(ClosedTopicSummaries.next(context))
        assertEquals("automatic", topic.topic.id)
        assertEquals("旧摘要 automatic", topic.topic.summary)
        assertTrue(topic.rows.single().hasConfirmedSelfSpeech)
        ClosedTopicSummaries.commit(context, topic, TopicText("标题", "我参加了讨论。"))
        assertNull(ClosedTopicSummaries.next(context))
        assertEquals(false to false, MemorySpeakerJobs.storeMatches(context, listOf(first.id to full), 0))
    }

    @Test fun workerEvidenceSearchAndExactReadShareACutoff() = runBlocking {
        val cutoff = day.summaryCutoff
        MemoryStore.save(context, transcript("eligible", -2000))
        MemoryStore.save(context, transcript("after-cutoff", -500))
        val tools = com.locusable.admh.application.memory.processingTools(context, cutoff)
        val search = tools.getValue("search_sources").execute(JSONObject().put("query", "Test transcript"))
        assertEquals(1, search.getJSONArray("sources").length())
        assertEquals("eligible", search.getJSONArray("sources").getJSONObject(0).getString("id"))
        val read = runCatching { tools.getValue("read_source").execute(JSONObject().put("id", "after-cutoff")) }
        assertTrue(read.exceptionOrNull() is IllegalArgumentException)
    }

    private fun workerEvents(items: JSONArray) = List(items.length(), items::getJSONObject)

    private fun workerReceipt(input: JSONArray, id: String) = JSONObject(workerEvents(input).single {
        it.optString("type") == "function_call_output" && it.optString("call_id") == id
    }.getString("output"))

    private fun workerTurn(vararg items: JSONObject) = JSONObject().put("status", "completed")
        .put("output", JSONArray(items.toList())).toString()

    private fun workerCall(id: String, name: String, args: String = "{}") = JSONObject().put("type", "function_call")
        .put("call_id", id).put("name", name).put("arguments", args)

    private fun transcript(id: String, fromCutoff: Long): MemorySegment {
        val start = day.summaryCutoff + fromCutoff
        return MemorySegment(id, "session", start, start + 1000, "Test transcript $id")
    }

    private fun result(title: String) = JSONObject().put("title", title)
        .put("body", "A test summary.").put("highlights", JSONArray())
}
