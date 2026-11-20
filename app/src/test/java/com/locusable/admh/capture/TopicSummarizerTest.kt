package com.locusable.admh.capture

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.TopicPartitionSkill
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
        val json=JSONObject().put("topics",JSONArray(sources.map {
            JSONObject()
                .put("title","数据库讨论").put("sources",JSONArray(it)).put("continues_previous",false)
        }))
        return toolResponse("partition_topics", json)
    }
    @Test fun invalidOutputNeverReturnsPartiallyAcceptedTopics() = runBlocking {
        var calls=0
        try {
            TopicPartitionSkill.partition(batch,config, execution = com.locusable.admh.application.agent.TaskExecution(maxSteps = 12)) { _,_,body -> calls++; response(body, listOf("invented")) }
            fail("Invalid evidence must not be accepted")
        } catch(_: com.locusable.admh.agent.AgentPausedException) { }
        assertEquals(12,calls)
    }
}
