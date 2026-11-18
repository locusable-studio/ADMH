package com.locusable.admh.agent

import com.locusable.admh.application.intake.IntakeAgent
import com.locusable.admh.domain.memory.CardMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionRecoveryTest {
@Test fun defaultLoopDoesNotPauseAfterArbitraryStepCounts() = runBlocking {
    var requests = 0
    val result = runToolSession<Int>(JSONArray(), next = {
        requests++
        "{\"tool\":\"next\"}"
    }) {
        AgentStep(JSONObject().put("status", "ok"), if (requests == 100) requests else null)
    }
    assertEquals(100, result)
}

    @Test fun exhaustedSliceResumesWithItsRecordedResult() = runBlocking {
        val history = JSONArray()
        var operations = 0
        try {
            runToolSession<String>(history, next = { "{\"tool\":\"read\"}" }, maxSteps = 1) {
                operations++
                AgentStep(JSONObject().put("status", "read"))
            }
            fail("Must pause")
        } catch (_: AgentPausedException) { }
        assertEquals("PAUSED", history.getJSONObject(history.length() - 1).getString("run_state"))
        val value = runToolSession(history, next = { "{\"tool\":\"finish\"}" }) { command ->
            assertEquals("finish", command.getString("tool"))
            AgentStep(JSONObject().put("status", "completed"), "done")
        }
        assertEquals("done", value)
        assertEquals(1, operations)
    }

    @Test fun intakeRestoresReadCandidatesBeforeResumingShowCards() = runBlocking {
        var snapshot: JSONArray? = null
        var calls = 0
        val card = CardMemory("card", 7, "保存的事项", "note", 1000)
        try {
            IntakeAgent(next = {
                if (++calls == 1) "{\"tool\":\"search\",\"query\":\"事项\"}" else throw CancellationException()
            }, checkpoint = { snapshot = JSONArray(it.toString()) }, search = { listOf(card) }).run("查找事项")
            fail("Must interrupt")
        } catch (_: CancellationException) { }
        val result = IntakeAgent(next = { "{\"tool\":\"show_cards\",\"ids\":[\"card\"]}" },
            search = { error("Must restore candidates") }).run("查找事项", snapshot)
        assertEquals(7, result.single().getJSONArray("queryCards").getJSONObject(0).getInt("revision"))
    }
}
