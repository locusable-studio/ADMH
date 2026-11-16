package com.locusable.admh.capture

import com.locusable.admh.application.memory.TopicPartitioner

import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.TopicBatch

import com.locusable.admh.ai.AiConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TopicSummarizerTest {
    private val config=AiConfig("https://example.test/v1","test","scripted",true)
    private val batch=TopicBatch(listOf(MemorySegment("a","s",1000,1100,"讨论红包金额"),
        MemorySegment("b","s",2000,2100,"数据库宕机需要排查")),null,emptyList())
    private fun response(vararg sources: List<String>, standalone: Boolean = false): String {
        val json=JSONObject().put("topics",JSONArray(sources.map {
            JSONObject()
                .put("sources",JSONArray(it)).put("continues_previous",false).put("standalone",standalone)
        }))
        return JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject().put("type","message")
            .put("content",JSONArray().put(JSONObject().put("type","output_text").put("text",json.toString()))))).toString()
    }
    @Test fun sendsWholeBatchAndRepairsReorderedSources() = runBlocking {
        var calls=0
        val result=TopicPartitioner.partition(batch,config) { _,_,body ->
            calls++
            val content=JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(2,content.getJSONArray("new_sources").length())
            val schema=body.getJSONObject("text").getJSONObject("format").getJSONObject("schema")
            assertFalse(schema.toString().contains("title"))
            assertFalse(schema.toString().contains("summary"))
            if(calls==1) response(listOf("b","a")) else response(listOf("a"),listOf("b"))
        }
        assertEquals(2,calls)
        assertEquals(listOf(listOf("a"),listOf("b")),result.map { it.sources })
    }
    @Test fun wholeBatchMayRemainStandalone() = runBlocking {
        val result = TopicPartitioner.partition(batch,config) { _,_,body ->
            assertTrue(body.getString("instructions").contains("不强行归组"))
            response(listOf("a","b"), standalone=true)
        }
        assertEquals(1,result.size)
        assertTrue(result.single().standalone)
        assertFalse(result.single().continues)
    }
    @Test fun invalidOutputNeverReturnsPartiallyAcceptedTopics() = runBlocking {
        var calls=0
        try {
            TopicPartitioner.partition(batch,config) { _,_,_ -> calls++; response(listOf("invented")) }
            fail("Invalid evidence must not be accepted")
        } catch(_: IllegalArgumentException) { }
        assertEquals(3,calls)
    }
    @Test fun fiftySourcesAreJudgedInOneRequestIncludingInterruption() = runBlocking {
        val rows = (1..50).map { i ->
            MemorySegment("m$i", "s", i * 1000L, i * 1000L + 100,
                if (i == 8) "没听清刚刚那句话" else "继续讨论数据库修复步骤$i")
        }
        var calls = 0
        val result = TopicPartitioner.partition(TopicBatch(rows, null, emptyList()), config) { _, _, body ->
            calls++
            val input = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(50, input.getJSONArray("new_sources").length())
            response(rows.map { it.id })
        }
        assertEquals(1, calls)
        assertEquals(listOf(rows.map { it.id }), result.map { it.sources })
    }

}
