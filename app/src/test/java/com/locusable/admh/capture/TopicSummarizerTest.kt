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
    @Test fun allowsNoTopicsWithoutRetrying() = runBlocking {
        var calls = 0
        val result = TopicPartitionSkill.partition(batch, config) { _, _, body -> calls++; response(body) }
        assertTrue(result.isEmpty())
        assertEquals(2, calls)
    }

    @Test fun allowsPartialGrouping() = runBlocking {
        val result = TopicPartitionSkill.partition(batch, config) { _, _, body -> response(body, listOf("b")) }
        assertEquals(listOf("b"), result.single().sources)
    }

    @Test fun sendsInterveningDiscussionAsContextButRejectsItsIdsAsNewSources() = runBlocking {
        val old = MemorySegment("old", "s", 100, 200, "讨论A")
        val middle = MemorySegment("middle", "s", 300, 400, "转入讨论B")
        val previous = com.locusable.admh.domain.memory.MemoryTopic("old", "A", "", 100, 200, 1)
        val inputBatch = batch.copy(previous = previous, context = listOf(old), interveningContext = listOf(middle))
        var calls = 0
        val result = TopicPartitionSkill.partition(inputBatch, config) { _, _, body ->
            calls++
            val input = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals("middle", input.getJSONArray("intervening_sources").getJSONObject(0).getString("id"))
            assertEquals("old", input.getJSONObject("previous_topic").getJSONArray("representative_sources").getJSONObject(0).getString("id"))
            assertEquals(2, input.getJSONArray("new_sources").length())
            if (calls == 1) response(body, listOf("middle", "a")) else response(body, listOf("a", "b"))
        }
        assertEquals(3, calls)
        assertEquals(listOf("a", "b"), result.single().sources)
        assertFalse(result.single().continues)
    }

    @Test fun sendsWholeBatchAndRepairsReorderedSources() = runBlocking {
        var calls=0
        val result=TopicPartitionSkill.partition(batch,config) { _,_,body ->
            calls++
            val content=JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(2,content.getJSONArray("new_sources").length())
            val schema=body.getJSONArray("tools").getJSONObject(0).getJSONObject("parameters")
            assertTrue(schema.toString().contains("title"))
            assertFalse(schema.toString().contains("summary"))
            assertFalse(schema.toString().contains("is_other"))
            if(calls==1) response(body, listOf("b","a")) else response(body, listOf("a"),listOf("b"))
        }
        assertEquals(3,calls)
        assertEquals(listOf(listOf("a"),listOf("b")),result.map { it.sources })
    }
    @Test fun invalidOutputNeverReturnsPartiallyAcceptedTopics() = runBlocking {
        var calls=0
        try {
            TopicPartitionSkill.partition(batch,config, execution = com.locusable.admh.application.agent.TaskExecution(maxSteps = 12)) { _,_,body -> calls++; response(body, listOf("invented")) }
            fail("Invalid evidence must not be accepted")
        } catch(_: com.locusable.admh.agent.AgentPausedException) { }
        assertEquals(12,calls)
    }
    @Test fun recoveredPartitionAlwaysReceivesWholeCurrentBatchInsteadOfOldPages() = runBlocking {
        val rows = (1..100).map { i ->
            MemorySegment("source-$i", "s", i * 1000L, i * 1000L + 100, "数据库讨论需要完整原文。".repeat(12))
        }
        val oldPage = JSONObject().put("section", "batch").put("content", "旧分页原文".repeat(4000))
        val history = JSONArray().put(JSONObject().put("role", "user").put("content", "旧输入"))
        repeat(12) { index ->
            history.put(com.locusable.admh.agent.AgentTranscript.toolResult("old-$index", "read_context", oldPage))
        }
        val execution = com.locusable.admh.application.agent.TaskExecution<List<com.locusable.admh.domain.memory.TopicDraft>>(history = history)
        var calls = 0
        val result = TopicPartitionSkill.partition(TopicBatch(rows, null, emptyList()), config, execution) { _, _, body ->
            calls++
            val messages = body.getJSONArray("input")
            val sources = JSONObject(messages.getJSONObject(0).getString("content")).getJSONArray("new_sources")
            assertEquals(rows.map { it.id }, (0 until sources.length()).map { sources.getJSONObject(it).getString("id") })
            assertFalse(messages.toString().contains("旧分页原文"))
            val tools = body.getJSONArray("tools").toString()
            assertFalse(tools.contains("read_context"))
            assertFalse(tools.contains("read_session"))
            if (calls == 1) toolResponse("skill", JSONObject().put("name", "partition_topics"))
            else response(body, listOf("source-1", "source-2"))
        }
        assertEquals(3, calls)
        assertEquals(listOf("source-1", "source-2"), result.single().sources)
    }

    @Test fun hundredSourcesStayTogetherThroughSkillAndFinish() = runBlocking {
        val rows = (1..100).map { i ->
            MemorySegment("m$i", "s", i * 1000L, i * 1000L + 100,
                if (i == 8) "没听清刚刚那句话" else "继续讨论数据库修复步骤$i")
        }
        var calls = 0
        val result = TopicPartitionSkill.partition(TopicBatch(rows, null, emptyList()), config) { _, _, body ->
            calls++
            val input = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(100, input.getJSONArray("new_sources").length())
            response(body, rows.map { it.id })
        }
        assertEquals(2, calls)
        assertEquals(listOf(rows.map { it.id }), result.map { it.sources })
    }

}
