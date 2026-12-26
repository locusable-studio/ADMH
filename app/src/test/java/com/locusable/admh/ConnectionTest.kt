package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.ResponsesClient
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConnectionTest {
    private val config = AiConfig(model = "test-model")

    private fun response(name: String, id: String, arguments: JSONObject): String {
        val call = JSONObject().put("type", "function_call").put("name", name)
            .put("call_id", id).put("arguments", arguments.toString())
        return JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
    }

    @Test fun verifiesToolResultWithoutRepeatingTheSameCall() = runBlocking {
        val tools = mutableListOf<String>()
        ResponsesClient.testConnection(config) { request, streaming ->
            val name = request.getJSONArray("tools").getJSONObject(0).getString("name")
            tools.add(name)
            if (!streaming) {
                response(name, "start", JSONObject().put("ok", true))
            } else {
                val input = request.getJSONArray("input")
                assertEquals("connection_test", input.getJSONObject(1).getString("name"))
                val result = input.getJSONObject(2)
                assertEquals("function_call_output", result.getString("type"))
                assertEquals("start", result.getString("call_id"))
                response(name, "finish", JSONObject(result.getString("output")))
            }
        }
        assertEquals(listOf("connection_test", "confirm_connection"), tools)
    }

    @Test fun rejectsMissingResultAndIncompleteResponses() = runBlocking {
        val start = response("connection_test", "start", JSONObject().put("ok", true))
        for (invalid in listOf(start, response("confirm_connection", "finish", JSONObject().put("code", "wrong")),
            """{"status":"incomplete","incomplete_details":{"reason":"max_messages"}}""")) {
            val result = runCatching {
                ResponsesClient.testConnection(config) { _, streaming -> if (streaming) invalid else start }
            }
            assertTrue(result.isFailure)
        }
    }
}
