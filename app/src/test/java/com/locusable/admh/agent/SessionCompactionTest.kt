package com.locusable.admh.agent

import com.locusable.admh.application.agent.SessionCompaction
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
