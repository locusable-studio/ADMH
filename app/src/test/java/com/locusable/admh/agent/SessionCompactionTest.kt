package com.locusable.admh.agent

import com.locusable.admh.application.agent.SessionCompaction
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.RequestContextLimitException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionCompactionTest {
    private fun request(messages: JSONArray): JSONObject = JSONObject()
        .put("model", "test").put("max_output_tokens", ContextTokens.CHAT_OUTPUT_TOKENS)
        .put("input", AgentTranscript.modelInput(messages))

    private fun text(role: String, content: String) = JSONObject().put("role", role).put("content", content)

    private fun calls(vararg ids: String): JSONObject = text("assistant", "").put("responseItems",
        JSONArray(ids.map { id -> JSONObject().put("type", "function_call").put("call_id", id)
            .put("name", "search_memory").put("arguments", JSONObject().put("query", "source-$id").toString()) }))

    private fun outputs(body: JSONObject): Map<String, JSONObject> {
        val input = body.getJSONArray("input")
        return (0 until input.length()).map(input::getJSONObject)
            .filter { it.optString("type") == "function_call_output" }.associateBy { it.getString("call_id") }
    }

    private fun assertPaired(body: JSONObject) {
        val input = body.getJSONArray("input")
        val items = (0 until input.length()).map(input::getJSONObject)
        val calls = items.filter { it.optString("type") == "function_call" }.map { it.getString("call_id") }
        val results = items.filter { it.optString("type") == "function_call_output" }.map { it.getString("call_id") }
        assertEquals(calls.toSet(), results.toSet())
        assertEquals(calls.size, calls.toSet().size)
        assertEquals(results.size, results.toSet().size)
        for (id in calls) assertTrue(items.indexOfFirst { it.optString("type") == "function_call" && it.optString("call_id") == id } <
            items.indexOfFirst { it.optString("type") == "function_call_output" && it.optString("call_id") == id })
    }

    private fun response(summary: String): String = JSONObject().put("status", "completed").put("output",
        JSONArray().put(JSONObject().put("type", "message").put("content", JSONArray().put(
            JSONObject().put("type", "output_text").put("text", summary))))).toString()

    @Test fun checkpointReplaysAndTheNextCompactionUsesOnlyTheCurrentSurface() = runBlocking {
        val disk = JSONArray()
        val long = " abc".repeat(ContextTokens.CONTEXT_WINDOW / 6 + 1)
        repeat(6) { disk.put(text("user", "original-$it:$long")) }
        val persist: suspend (JSONArray) -> Unit = { events ->
            for (index in 0 until events.length()) disk.put(events.getJSONObject(index))
        }
        var summaryCalls = 0
        val summarize: suspend (JSONObject) -> String = { body ->
            summaryCalls++
            val input = body.getJSONArray("input").toString()
            if (summaryCalls == 1) assertTrue(input.contains("original-0"))
            else {
                assertTrue(input.contains("<compacted-summary>\\ncheckpoint A"))
                assertFalse(input.contains("original-0"))
            }
            response(if (summaryCalls == 1) "checkpoint A" else "checkpoint B")
        }
        suspend fun next(): String = SessionCompaction.complete(JSONArray(disk.toString()), ::request, persist, summarize) {
            it.getJSONArray("input").toString()
        }

        val first = next()
        assertEquals(1, summaryCalls)
        assertTrue(first.contains("checkpoint A"))
        assertFalse(first.contains("original-0"))
        assertEquals(first, next())
        assertEquals(1, summaryCalls)

        repeat(4) { disk.put(text("assistant", "later-$it:$long")) }
        val second = next()
        assertEquals(2, summaryCalls)
        assertTrue(second.contains("checkpoint B"))
        assertFalse(second.contains("checkpoint A"))
        assertTrue(disk.getJSONObject(0).getString("content").startsWith("original-0"))
        assertEquals(second, next())
        assertEquals(2, summaryCalls)
    }

    @Test fun onlyFinishedTurnToolResultsArePruned() = runBlocking {
        val large = "detail ".repeat(1_600)
        val history = JSONArray()
            .put(text("user", "older"))
            .put(AgentTranscript.toolResult("old", "search_memory", JSONObject().put("rows", large)))
            .put(text("assistant", "done").put("responseCompleted", true))
            .put(text("user", "current"))
            .put(AgentTranscript.toolResult("current", "search_memory", JSONObject().put("rows", large)))
        val result = SessionCompaction.complete(history, ::request, {}, { error("local pruning is enough") },
            preserveActiveTurn = true) { it.getJSONArray("input").toString() }
        val outputs = JSONArray(result)
        val byId = (0 until outputs.length()).map(outputs::getJSONObject)
            .filter { it.optString("type") == "function_call_output" }.associateBy { it.getString("call_id") }
        assertTrue(byId.getValue("old").getString("output").contains("pruned"))
        assertEquals(large, JSONObject(byId.getValue("current").getString("output")).getString("rows"))
        assertEquals(large, JSONObject(history.getJSONObject(1).getString("content")).getString("rows"))
    }

    @Test fun activeToolResultsRemainCompleteEvenWhenProviderRejectsTheRequest() = runBlocking {
        val raw = " detail".repeat(36_000)
        val history = JSONArray().put(text("user", "current")).put(calls("older", "newer"))
            .put(AgentTranscript.toolResult("older", "search_memory", JSONObject().put("rows", raw)))
            .put(AgentTranscript.toolResult("newer", "search_memory", JSONObject().put("rows", raw)))
        var calls = 0
        val failure = RequestContextLimitException()
        val error = runCatching {
            SessionCompaction.complete(history, ::request, { error("active results must not be replaced") },
                { error("no completed turn") }, preserveActiveTurn = true) { body ->
                calls++
                assertPaired(body)
                for (output in outputs(body).values) assertEquals(raw, JSONObject(output.getString("output")).getString("rows"))
                throw failure
            }
        }.exceptionOrNull()
        assertTrue(error === failure)
        assertEquals(1, calls)
    }

    @Test fun legacyPrunedResultCanBeReducedAgainUsingItsImmutableSource() = runBlocking {
        val raw = " detail".repeat(4_000)
        val original = AgentTranscript.toolResult("old", "search_memory", JSONObject().put("rows", raw))
            .put("journal_position", 4321)
        val preview = JSONObject(original.toString()).put("content", raw.take(4096) + " old preview " + raw.takeLast(1024))
        val history = JSONArray().put(text("user", "old goal")).put(original)
            .put(text("assistant", "done").put("responseCompleted", true)).put(text("user", "new exact goal"))
            .put(JSONObject().put("compaction", "prune").put("shadowed", JSONArray().put(1)))
            .put(JSONObject().put("surface_replace", JSONObject().put("start", 1).put("end", 1)
                .put("sources", JSONArray().put(1)).put("audit", 4).put("message", preview)))
        suspend fun next(): String = SessionCompaction.complete(history, ::request, {},
            { error("pruning is sufficient") }, preserveActiveTurn = true) {
            outputs(it).getValue("old").getString("output")
        }
        val clipped = next()
        assertTrue(clipped.length < preview.getString("content").length)
        assertTrue(clipped.contains("recall_conversation with event_position=4321"))
        assertEquals(raw, JSONObject(history.getJSONObject(1).getString("content")).getString("rows"))
        val size = history.length()
        assertEquals(clipped, next())
        assertEquals(size, history.length())
    }

    @Test fun overflowKeepsToolCallsTogetherAcrossPauseEvents() = runBlocking {
        val history = JSONArray().put(text("user", "older request ".repeat(500)))
            .put(calls("first", "second"))
            .put(AgentTranscript.toolResult("first", "search_memory", JSONObject().put("rows", 1)))
            .put(text("system", "paused"))
            .put(AgentTranscript.toolResult("second", "search_memory", JSONObject().put("rows", 2)))
        var attempts = 0
        val result = SessionCompaction.complete(history, ::request, {}, { body ->
            val input = body.getJSONArray("input").toString()
            assertTrue(input.contains("older request"))
            assertFalse(input.contains("source-first"))
            response("Earlier request")
        }) { body ->
            if (attempts++ == 0) throw RequestContextLimitException()
            assertPaired(body)
            assertTrue(body.getJSONArray("input").toString().contains("source-second"))
            "completed"
        }
        assertEquals("completed", result)
        assertEquals(2, attempts)
    }

    @Test fun overflowWithoutASafeReductionDoesNotRetryOrHideTheOriginalFailure() = runBlocking {
        val history = JSONArray().put(text("user", "only the current request"))
        val failure = RequestContextLimitException()
        var calls = 0
        try {
            SessionCompaction.complete(history, ::request, { error("nothing can be replaced") },
                { error("the active user must not be summarized") }, preserveActiveTurn = true) {
                calls++
                throw failure
            }
            error("expected context budget failure")
        } catch (error: RequestContextLimitException) {
            assertTrue(error === failure)
        }
        assertEquals(1, calls)
        assertEquals(1, history.length())
    }

    @Test fun failedCompactionRecordsUsageAndWaitsForMeaningfulGrowth() = runBlocking {
        val history = JSONArray()
        val long = " abc".repeat(ContextTokens.CONTEXT_WINDOW / 6)
        repeat(6) { history.put(text("user", "message-$it:$long")) }
        var summaries = 0
        suspend fun next() = SessionCompaction.complete(history, ::request, {}, {
            summaries++
            if (summaries == 1) JSONObject().put("status", "incomplete")
                .put("incomplete_details", JSONObject().put("reason", "max_output_tokens"))
                .put("usage", JSONObject().put("input_tokens", 120_000).put("output_tokens", 2_048)).toString()
            else response("short checkpoint")
        }) { "reply" }
        assertEquals("reply", next())
        val failure = history.getJSONObject(history.length() - 1)
        assertEquals("max_output_tokens", failure.getString("incompleteReason"))
        assertEquals(2_048, failure.getJSONObject("usage").getInt("output_tokens"))
        history.put(text("user", "small addition"))
        assertEquals("reply", next())
        assertEquals(1, summaries)
        history.put(text("user", "new details:$long"))
        assertEquals("reply", next())
        assertEquals(2, summaries)
    }
}
