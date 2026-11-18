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
    private fun note(text: String) = JSONObject().put("text", text).put("category", "note")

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
