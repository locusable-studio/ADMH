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
    private fun response(vararg sources: List<String>): String {
        val json=JSONObject().put("topics",JSONArray(sources.map {
            JSONObject()
                .put("title","数据库讨论").put("sources",JSONArray(it)).put("continues_previous",false)
        }))
        return JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject().put("type","message")
            .put("content",JSONArray().put(JSONObject().put("type","output_text").put("text",json.toString()))))).toString()
    }
    @Test fun allowsNoTopicsWithoutRetrying() = runBlocking {
        var calls = 0
        val result = TopicPartitioner.partition(batch, config) { _, _, _ -> calls++; response() }
        assertTrue(result.isEmpty())
        assertEquals(1, calls)
    }

    @Test fun allowsPartialGrouping() = runBlocking {
        val result = TopicPartitioner.partition(batch, config) { _, _, _ -> response(listOf("b")) }
        assertEquals(listOf("b"), result.single().sources)
    }

    @Test fun sendsInterveningDiscussionAsContextButRejectsItsIdsAsNewSources() = runBlocking {
        val old = MemorySegment("old", "s", 100, 200, "讨论A")
        val middle = MemorySegment("middle", "s", 300, 400, "转入讨论B")
        val previous = com.locusable.admh.domain.memory.MemoryTopic("old", "A", "", 100, 200, 1)
        val inputBatch = batch.copy(previous = previous, context = listOf(old), interveningContext = listOf(middle))
        var calls = 0
        val result = TopicPartitioner.partition(inputBatch, config) { _, _, body ->
            calls++
            val input = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals("middle", input.getJSONArray("intervening_sources").getJSONObject(0).getString("id"))
            assertEquals("old", input.getJSONObject("previous_topic").getJSONArray("representative_sources").getJSONObject(0).getString("id"))
            assertEquals(2, input.getJSONArray("new_sources").length())
            if (calls == 1) response(listOf("middle", "a")) else response(listOf("a", "b"))
        }
        assertEquals(2, calls)
        assertEquals(listOf("a", "b"), result.single().sources)
        assertFalse(result.single().continues)
    }

    @Test fun sendsWholeBatchAndRepairsReorderedSources() = runBlocking {
        var calls=0
        val result=TopicPartitioner.partition(batch,config) { _,_,body ->
            calls++
            val content=JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(2,content.getJSONArray("new_sources").length())
            val schema=body.getJSONObject("text").getJSONObject("format").getJSONObject("schema")
            assertTrue(schema.toString().contains("title"))
            assertFalse(schema.toString().contains("summary"))
            assertFalse(schema.toString().contains("is_other"))
            if(calls==1) response(listOf("b","a")) else response(listOf("a"),listOf("b"))
        }
        assertEquals(2,calls)
        assertEquals(listOf(listOf("a"),listOf("b")),result.map { it.sources })
    }
    @Test fun invalidOutputNeverReturnsPartiallyAcceptedTopics() = runBlocking {
        var calls=0
        try {
            TopicPartitioner.partition(batch,config) { _,_,_ -> calls++; response(listOf("invented")) }
            fail("Invalid evidence must not be accepted")
        } catch(_: IllegalArgumentException) { }
        assertEquals(3,calls)
    }
    @Test fun hundredSourcesAreJudgedInOneRequestIncludingInterruption() = runBlocking {
        val rows = (1..100).map { i ->
            MemorySegment("m$i", "s", i * 1000L, i * 1000L + 100,
                if (i == 8) "没听清刚刚那句话" else "继续讨论数据库修复步骤$i")
        }
        var calls = 0
        val result = TopicPartitioner.partition(TopicBatch(rows, null, emptyList()), config) { _, _, body ->
            calls++
            val input = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(100, input.getJSONArray("new_sources").length())
            response(rows.map { it.id })
        }
        assertEquals(1, calls)
        assertEquals(listOf(rows.map { it.id }), result.map { it.sources })
    }

}
