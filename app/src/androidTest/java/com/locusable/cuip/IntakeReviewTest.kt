package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.RecordingDatabase
import com.locusable.cuip.data.memory.CardMemoryRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeReviewTest {
    private fun stage(text: String) = JSONObject().put("tool", "stage").put("text", text).toString()
    private val finish = """{"tool":"finish"}"""
    private fun note(text: String) = JSONObject().put("text", text).put("category", "note")

    @Test fun failedExtractionCannotBecomeACompletedCard() = runBlocking {
        val commands = ArrayDeque(listOf(stage("原文"), stage("原文"), finish))
        var extractions = 0
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { text, _ ->
            note(text).apply { if (extractions++ == 0) put("aiError", "internal failure") }
        }, review = { _, drafts, _ ->
            assertTrue(drafts.all { it.optString("aiError").isBlank() })
            IntakeVerdict("complete", "none")
        }).run("原文")
        assertEquals(2, extractions)
        assertEquals(1, result.size)
        assertEquals("原文", result.single().getString("text"))
    }

    @Test fun malformedReviewCanBeRetriedWithoutRejectingUnchangedDraft() = runBlocking {
        val commands = ArrayDeque(listOf(stage("原文"), finish, finish))
        var reviews = 0
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { text, _ -> note(text) },
            review = { _, _, _ ->
                if (reviews++ == 0) IntakeReviewProtocol.parse("{}") else IntakeVerdict("complete", "none")
            }).run("原文")
        assertEquals(2, reviews)
        assertEquals("complete", result.single().getJSONObject("intakeReview").getString("completion"))
    }

    @Test fun invalidStageDoesNotConsumeSourceOrPoisonLaterDrafts() = runBlocking {
        val commands = ArrayDeque(listOf(stage("原文"), stage("原文"), finish))
        var extractions = 0
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { text, _ ->
            if (extractions++ == 0) note(text).put("category", "todo") else note(text)
        }, review = { _, _, _ -> IntakeVerdict("complete", "none") }).run("原文")
        assertEquals(2, extractions)
        assertEquals(1, result.size)
        assertEquals("note", result.single().getString("category"))
    }

    @Test fun retryFeedsBackAndRebuildsDraftsBeforeApproval() = runBlocking {
        val commands = ArrayDeque(listOf(stage("甲，乙"), finish, stage("甲，"), stage("乙"), finish))
        var reviews = 0
        val feedback = mutableListOf<String>()
        val result = IntakeAgent(next = { history ->
            if (reviews == 1 && commands.size == 3) assertTrue(history.toString().contains("rejectedDrafts"))
            commands.removeFirst()
        }, search = { emptyList() }, extract = { text, _ -> note(text) }, repair = { text, reason, _ ->
            feedback.add(reason); note(text)
        }, review = { _, drafts, _ ->
            reviews++
            if (drafts.size == 1) IntakeVerdict("continue", "split") else IntakeVerdict("complete", "none")
        }).run("甲，乙")
        assertEquals(2, reviews)
        assertEquals(2, feedback.size)
        assertTrue(feedback.all { it.contains("拆分") })
        assertEquals(listOf("甲，", "乙"), result.map { it.getString("text") })
        assertTrue(result.all { it.getJSONObject("intakeReview").getString("completion") == "complete" })
    }

    @Test fun unchangedRejectedDraftStopsWithoutAnotherReview() = runBlocking {
        val commands = ArrayDeque(listOf(stage("原文"), finish, stage("原文"), finish))
        var reviews = 0
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { text, _ -> note(text) },
            review = { _, _, _ -> reviews++; IntakeVerdict("continue", "category") }).run("原文")
        assertEquals(1, reviews)
        assertEquals("error", result.single().getString("aiState"))
        assertEquals("原文", result.single().getString("text"))
        assertTrue(result.single().getString("aiError").contains("自动整理"))
    }

    @Test fun clarificationStopsAndPersistsOnlyAnInactiveNote() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = "请帮忙安排还钱"
        val commands = ArrayDeque(listOf(stage(source), finish))
        val draft = note(source).put("category", "todo").put("reminderText", "还钱")
            .put("reminderState", "needs_time").put("reminderAt", 0)
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { _, _ -> draft },
            review = { _, _, _ -> IntakeVerdict("clarify", "time", question = "哪一天几点？") }).run(source)
        val id = CardRepository.save(context, floatArrayOf(0.1f), source)!!
        try {
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, id)!!, result))
            val record = CardRepository.get(context, id)!!
            assertEquals("needs_confirmation", record.aiState)
            assertEquals("note", record.category)
            assertEquals("none", record.reminderState)
            assertNull(record.reminderAt)
            assertFalse(record.vectorEligible)
            assertTrue(record.aiError.contains("时间"))
            val root = RecordingDatabase.get(context).read(id)!!
            assertEquals(1, root.getJSONArray("proposedDrafts").length())
            assertFalse(CardMemoryRepository.search(context, source, "exclude-nothing").toString().contains(id))
        } finally { CardRepository.delete(context, id) }
    }

    @Test fun hardValidationPreventsReviewingIncompleteOrInvalidDrafts() = runBlocking {
        val commands = ArrayDeque(listOf(stage("甲，"), finish, stage("乙"), finish))
        var reviews = 0
        IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { text, _ -> note(text) },
            review = { _, _, _ -> reviews++; IntakeVerdict("complete", "none") }).run("甲，乙")
        assertEquals(1, reviews)
        val invalid = note("甲").put("sourceStart", 0).put("sourceEnd", 1)
            .put("category", "ledger").put("ledgerEntry", JSONObject().put("amount", "-10"))
        assertTrue(runCatching { IntakeReview.validate("甲", listOf(invalid)) }.isFailure)
    }

    @Test fun reviewBudgetStopsChangingButUnsuccessfulDrafts() = runBlocking {
        var calls = 0
        var drafts = 0
        var reviews = 0
        val result = IntakeAgent(next = { if (calls++ % 2 == 0) stage("原文") else finish }, search = { emptyList() },
            extract = { text, _ -> note(text).put("category", "todo").put("reminderText", "事项${drafts++}")
                .put("reminderState", "scheduled").put("reminderAt", 1900000000000L) },
            review = { _, _, _ -> reviews++; IntakeVerdict("continue", "facts") }).run("原文")
        assertEquals(3, reviews)
        assertEquals(8, calls)
        assertEquals("error", result.single().getString("aiState"))
    }

    @Test fun missingExtractionIsRepairedInsteadOfBlamingUser() {
        val draft = note("提醒我明天取快递").put("category", "todo").put("reminderState", "needs_time")
        val verdict = IntakeReview.enforceRequiredTime(IntakeVerdict("complete", "none"), listOf(draft))
        assertEquals("continue", verdict.completion)
        assertEquals("time", verdict.issue)
        val specific = IntakeVerdict("clarify", "time", question = "明天几点取快递？")
        assertEquals(specific, IntakeReview.enforceRequiredTime(specific, listOf(draft)))
        draft.put("reminderState", "scheduled")
        assertEquals("complete", IntakeReview.enforceRequiredTime(IntakeVerdict("complete", "none"), listOf(draft)).completion)
    }

    @Test fun inconsistentOrUnknownReviewNeverPasses() {
        fun body(completion: String, issue: String) = """{"answers":{"completion":{"choice":"$completion"},"issue":{"choice":"$issue"}}}"""
        assertEquals("complete", IntakeReviewProtocol.parse(body("complete", "none")).completion)
        assertTrue(runCatching { IntakeReviewProtocol.parse(body("complete", "facts")) }.isFailure)
        assertTrue(runCatching { IntakeReviewProtocol.parse(body("continue", "none")) }.isFailure)
        assertTrue(runCatching { IntakeReviewProtocol.parse(body("unknown", "other")) }.isFailure)
        assertTrue(runCatching { IntakeReviewProtocol.parse(body("clarify", "unknown")) }.isFailure)
    }

    @Test fun confidenceAndJsonKeyOrderDoNotBypassDuplicateGuard() {
        val first = note("原文").put("decision", JSONObject().put("confidence", 0.8))
        val second = JSONObject().put("decision", JSONObject().put("confidence", 0.9)).put("category", "note").put("text", "原文")
        assertEquals(IntakeReview.fingerprint(listOf(first)), IntakeReview.fingerprint(listOf(second)))
    }

    @Test fun reviewTransportFailurePropagatesWithoutCommit() = runBlocking {
        val commands = ArrayDeque(listOf(stage("原文"), finish))
        val result = runCatching { IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() }, extract = { text, _ -> note(text) },
            review = { _, _, _ -> throw java.io.IOException("offline") }).run("原文") }
        assertTrue(result.exceptionOrNull() is java.io.IOException)
    }
}
