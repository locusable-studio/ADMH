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
    @Test fun defaultLoopStopsAfterFiftyRounds() = runBlocking {
        var requests = 0
        var executions = 0
        val history = JSONArray()
        try {
            runToolSession<Int>(history, next = {
                requests++
                "{\"tool\":\"next\"}"
            }) {
                executions++
                AgentStep(JSONObject().put("status", "ok"))
            }
            fail("Must end at the turn limit")
        } catch (_: AgentTurnLimitException) { }
        assertEquals(50, requests)
        assertEquals(50, executions)
        assertEquals("FAILED", history.getJSONObject(history.length() - 1).getString("run_state"))
    }

    @Test fun completionOnFiftiethRoundSucceeds() = runBlocking {
        var requests = 0
        val result = runToolSession<Int>(JSONArray(), next = {
            requests++
            "{\"tool\":\"next\"}"
        }) {
            AgentStep(JSONObject(), if (requests == 50) requests else null)
        }
        assertEquals(50, result)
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
            assertEquals("finish", command.name)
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

    @Test fun intakeRestoresCompletedClarificationWithoutRequestingTheModelAgain() = runBlocking {
        var durable = JSONArray()
        val initial = IntakeAgent(
            next = { """{"tool":"clarify","question":"哪一天？","issue":"other"}""" },
            checkpoint = { history ->
                val events = List(history.length()) { history.getJSONObject(it) }
                if (events.any { it.optBoolean("terminal") }) {
                    assertFalse(events.any { it.has("pending_command") })
                    assertTrue(events.any { it.has("completed_step") })
                }
                durable = JSONArray(history.toString())
            },
            search = { emptyList() },
        ).run("安排会议")
        val resumed = IntakeAgent(next = { error("Completed turn must not request the model") },
            search = { error("Completed turn must not search") }).run("安排会议", durable)
        assertEquals(initial.single().toString(), resumed.single().toString())
        assertFalse(AgentTranscript.modelInput(durable).toString().contains("completed_step"))

        durable.put(JSONObject().put("role", "user").put("content", "取消"))
        var requests = 0
        val nextTurn = IntakeAgent(next = {
            requests++
            """{"tool":"cancel"}"""
        }, search = { emptyList() }).run("取消", durable)
        assertEquals(1, requests)
        assertTrue(nextTurn.single().getBoolean("cancelIntake"))
    }

    @Test fun intakeRestoresLegacyTerminalResultBeforeClearingPendingCall() = runBlocking {
        val command = """{"tool":"clarify","_callId":"legacy","question":"哪一天？","issue":"other"}"""
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", "安排会议"))
            .put(JSONObject().put("role", "assistant").put("content", command)
                .put("pending_command", command).put("pending_id", "legacy"))
            .put(AgentTranscript.toolResult("legacy", "clarify",
                JSONObject().put("status", "awaiting_user").put("question", "哪一天？")).put("terminal", true))
        val expected = IntakeAgent(next = { command }, search = { emptyList() }).run("安排会议")
        val resumed = IntakeAgent(next = { error("Completed legacy turn must not request the model") },
            search = { error("Must not search") }).run("安排会议", history)
        assertEquals(expected.single().toString(), resumed.single().toString())
    }
}
