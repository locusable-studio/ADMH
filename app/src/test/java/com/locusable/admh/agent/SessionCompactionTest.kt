package com.locusable.admh.agent

import com.locusable.admh.ai.AiHttpException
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
        val long = " abc".repeat(ContextTokens.CONTEXT_WINDOW / 9 + 1)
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

    @Test fun confirmedOverflowRetriesAfterPruningAndKeepsToolPair() = runBlocking {
        val tool = text("tool", "head" + " middle ".repeat(1300) + "tail")
            .put("callId", "call").put("tool", "read_note")
        val log = JSONArray().put(JSONObject().put("role", "assistant").put("responseItems", JSONArray().put(
            JSONObject().put("type", "function_call").put("name", "read_note")
                .put("call_id", "call").put("arguments", "{}"))))
            .put(tool)
        var calls = 0
        SessionCompaction.complete(log, ::request, {}, { error("Pruning is sufficient") }) { body ->
            if (++calls == 1) throw AiHttpException(400, "overflow", "context_length_exceeded")
            val input = body.getJSONArray("input")
            assertEquals("function_call", input.getJSONObject(0).getString("type"))
            val output = input.getJSONObject(1)
            assertEquals("function_call_output", output.getString("type"))
            assertEquals("call", output.getString("call_id"))
            assertTrue(output.getString("output").contains("tool result middle pruned"))
            "done"
        }
        assertEquals(2, calls)
        assertEquals(tool.getString("content"), log.getJSONObject(1).getString("content"))
    }
}
