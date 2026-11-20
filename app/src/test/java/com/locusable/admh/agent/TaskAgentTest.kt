package com.locusable.admh.agent


import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.MemoryExtractionTool
import com.locusable.admh.capture.toolResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TaskAgentTest {
    private val config = AiConfig("https://example.test/v1", "test", "scripted", true)
    private val source = JSONObject().put("id", "a").put("text", "周五下午三点截止提交材料").put("started_at", 1000)
    private fun skill() = MemoryExtractionTool(mapOf("a" to source), emptyMap()) { _, draft, _ ->
        JSONObject().put("category", draft.getString("category")).put("reminderAt", 123456L)
    }
    private fun card(id: String = "a", text: String = "周五下午三点截止提交材料") = JSONObject()
        .put("title", "材料截止时间").put("content", text).put("sources", JSONArray(listOf(id)))
    private fun cards(vararg values: JSONObject) = JSONObject().put("cards", JSONArray(values.toList()))
    private fun input() = JSONArray().put(JSONObject().put("role", "user").put("content", JSONArray().put(source).toString()))

    @Test fun invalidSubmissionOnlyWritesAfterModelCorrectsEvidence() = runBlocking {
        var requests = 0
        var writes = 0
        runTaskAgent(config, input(), skill(), execution = TaskExecution(commit = { _, _ -> writes++ })) { _, _, body ->
            if (++requests == 1) toolResponse("extract_memories", cards(card("invented")))
            else {
                assertEquals(0, writes)
                val messages = body.getJSONArray("input")
                val output = JSONObject(messages.getJSONObject(messages.length() - 1).getString("output"))
                assertTrue(output.has("error"))
                toolResponse("extract_memories", cards(card()))
            }
        }
        assertEquals(2, requests)
        assertEquals(1, writes)
    }

    @Test fun journaledCommitResumesWithoutAnotherModelRequestOrDuplicateWrite() = runBlocking {
        var interrupted: JSONArray? = null
        try {
            runTaskAgent(config, input(), skill(), execution = TaskExecution(
                checkpoint = { interrupted = JSONArray(it.toString()) },
                commit = { _, _ -> throw CancellationException() },
            )) { _, _, _ -> toolResponse("extract_memories", cards(card())) }
            fail("Expected interrupted commit")
        } catch (_: CancellationException) { }

        var completed: JSONArray? = null
        var writes = 0
        val result = runTaskAgent(config, input(), skill(), execution = TaskExecution(
            history = interrupted, checkpoint = { completed = JSONArray(it.toString()) },
            commit = { _, _ -> writes++ },
        )) { _, _, _ -> error("A pending call already carries the decision") }
        val recovered = runTaskAgent(config, input(), skill(), execution = TaskExecution(
            history = completed, commit = { _, _ -> error("Already committed") },
        )) { _, _, _ -> error("A committed call already concluded the task") }
        assertEquals(1, writes)
        assertEquals(result.single().toString(), recovered.single().toString())
    }

}
