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
import com.locusable.admh.application.memory.boundedDailyOverview
import com.locusable.admh.application.memory.drainMemoryQueue
import com.locusable.admh.application.memory.processDailySummaryPrefix
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.capture.drainAmbientChunks
import com.locusable.admh.capture.recoverTranscriptionOnModelReady
import com.locusable.admh.capture.shouldRetryAmbientTranscription
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.DailyMemoryStore
import com.locusable.admh.data.memory.DailySnapshotChangedException
import com.locusable.admh.data.memory.MEMORY_PROCESSING_INTERVAL_MINUTES
import com.locusable.admh.data.memory.MemoryProcessingQueue
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.speech.ModelState
import com.locusable.admh.tools.JsonSchema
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

    private fun transcript(id: String, fromCutoff: Long): MemorySegment {
        val start = day.summaryCutoff + fromCutoff
        return MemorySegment(id, "session", start, start + 1000, "Test transcript $id")
    }

    private fun result(title: String) = JSONObject().put("title", title)
        .put("body", "A test summary.").put("highlights", JSONArray())
}
