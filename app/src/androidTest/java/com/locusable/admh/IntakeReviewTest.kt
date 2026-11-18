package com.locusable.admh

import com.locusable.admh.agent.*
import com.locusable.admh.application.intake.ClarificationTool
import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.application.intake.IntakeReview
import com.locusable.admh.application.intake.SourceEvidence
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IntakeReviewTest {
    private fun stage(text: String) = JSONObject().put("tool", "stage").put("text", text).toString()
    private fun note(text: String) = JSONObject().put("text", text).put("category", "note")

    @Test fun failedExtractionIsReturnedToTheSameAgentForRepair() = runBlocking {
        val commands = ArrayDeque(listOf(stage("原文"), stage("原文"), """{"tool":"finish"}"""))
        var extractions = 0
        val result = IntakeAgent(next = { history ->
            if (extractions == 1) assertTrue(history.toString().contains("error"))
            commands.removeFirst()
        }, search = { emptyList() }, extract = { text, _ ->
            note(text).apply { if (extractions++ == 0) put("aiError", "internal failure") }
        }).run("原文")
        assertEquals(2, extractions)
        assertEquals(1, result.size)
    }

    @Test fun dialogueAcknowledgementIsNotRequiredInCardEvidence() {
        val source = "明天取快递\n是的\n下午三点"
        val entry = JSONObject().put("evidence", JSONArray(listOf("明天取快递", "下午三点")))
        val draft = note(SourceEvidence.text(entry, source))
        SourceEvidence.attach(draft, entry, source)
        IntakeReview.validate(source, listOf(draft))
        assertEquals("明天取快递\n下午三点", draft.getString("text"))
        draft.getJSONArray("sourceEvidence").getJSONObject(0).put("start", 1)
        assertTrue(runCatching { IntakeReview.validate(source, listOf(draft)) }.isFailure)
    }

    @Test fun missingTimeCannotBeSubmittedAndModelChoosesSpecificQuestion() = runBlocking {
        val commands = ArrayDeque(listOf(stage("明天取快递"), """{"tool":"clarify","issue":"time","question":"明天几点提醒你？"}"""))
        var saved = JSONArray()
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() },
            checkpoint = { saved = JSONArray(it.toString()) }, extract = { text, _ -> note(text)
                .put("category", "todo").put("reminderText", "取快递").put("reminderState", "needs_time").put("reminderAt", 0) }).run("明天取快递")
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertEquals("明天几点提醒你？", result.single().getJSONObject("intakeReview").getString("question"))
        assertTrue(saved.toString().contains("awaiting_user"))
    }

    @Test fun malformedClarificationIsRejected() {
        assertTrue(runCatching { ClarificationTool.clarification(JSONObject().put("issue", "unknown").put("question", "?")) }.isFailure)
        assertTrue(runCatching { ClarificationTool.clarification(JSONObject().put("issue", "time").put("question", "")) }.isFailure)
    }

    @Test fun duplicateDraftsAreRejectedRegardlessOfJsonKeyOrder() {
        val first = note("原文")
        val second = JSONObject().put("category", "note").put("text", "原文")
        assertEquals(IntakeReview.fingerprint(listOf(first)), IntakeReview.fingerprint(listOf(second)))
        assertTrue(runCatching { IntakeReview.validate("原文", listOf(first, second)) }.isFailure)
    }

    @Test fun repeatedFailuresStopAtStepBudget() = runBlocking {
        var calls = 0
        val failure = runCatching { IntakeAgent(next = { calls++; "not JSON" }, search = { emptyList() }).run("原文") }.exceptionOrNull()
        assertNotNull(failure)
        assertEquals(24, calls)
    }

    @Test fun transportFailurePropagatesWithoutCommit() = runBlocking {
        val failure = runCatching { IntakeAgent(next = { throw java.io.IOException("offline") }, search = { emptyList() }).run("原文") }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
    }
}
