package com.locusable.admh.capture

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.TopicPartitionSkill
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.TopicBatch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TopicSummarizerTest {
    private val config=AiConfig("https://example.test/v1","test","scripted",true)
    private val batch=TopicBatch(listOf(MemorySegment("a","s",1000,1100,"讨论红包金额"),
        MemorySegment("b","s",2000,2100,"数据库宕机需要排查")),null,emptyList())
    private fun response(body: JSONObject, vararg sources: List<String>): String {
        if (validated(body)) return toolResponse("finish", JSONObject())
        val json=JSONObject().put("pending_from", "").put("topics",JSONArray(sources.map {
            JSONObject()
                .put("opening", JSONObject().put("id", it.first()).put("quote", "今天能确认预算吗"))
                .put("response", JSONObject().put("id", it.last()).put("quote", "下午先核对工期"))
                .put("title","数据库讨论").put("sources",JSONArray(it)).put("continues_previous",false)
        }))
        return toolResponse("partition_topics", json)
    }
    @Test fun singleTranscriptCanContainAnEntireConversation() = runBlocking {
        val segment = batch.memories.first().copy(text = "今天能确认预算吗？能，下午先核对工期。")
        val input = batch.copy(memories = listOf(segment))
        val groups = TopicPartitionSkill.partition(input, config, execution = TaskExecution(commit = { _, _ -> })) { _, _, body ->
            response(body, listOf(segment.id))
        }
        assertEquals(listOf(listOf(segment.id)), groups.topics.map { it.sources })
    }

    @Test fun invalidOutputNeverReturnsPartiallyAcceptedTopics() = runBlocking {
        var calls = 0
        var saved = JSONArray()
        val request: suspend (AiConfig, com.locusable.admh.ai.AiProfile, JSONObject) -> String = { _, _, body ->
            calls++
            assertFalse(body.toString().contains("model_request_attempt"))
            response(body, listOf("invented"))
        }
        repeat(2) {
            try {
                TopicPartitionSkill.partition(batch, config, execution = TaskExecution(
                    history = JSONArray(saved.toString()), checkpoint = { saved = JSONArray(it.toString()) },
                ), request = request)
                fail("Invalid evidence must not be accepted")
            } catch (_: AgentRequestLimitException) { }
            assertEquals(3, calls)
        }
    }
}
