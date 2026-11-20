package com.locusable.admh.capture

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.TaskExecution
import com.locusable.admh.application.memory.TopicSummarySkill
import com.locusable.admh.domain.memory.ClosedTopicBatch
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TopicText
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ClosedTopicSummaryTest {
    private val config=AiConfig("https://example.test/v1","test","scripted",true)
    private val topic=MemoryTopic("a","","",1000,2000,2,closed=true)
    private val batch=ClosedTopicBatch(topic,listOf(MemorySegment("a","s",1000,1100,"讨论系统宕机")),null,-1,"",true)
    private fun response(title: String, summary: String): String {
        val json=JSONObject().put("title",title).put("summary",summary)
        return toolResponse("summarize_topic", json)
    }
    @Test fun openTopicNeverTriggersTitleRequest() = runBlocking {
        var called=false
        try {
            TopicSummarySkill.summarize(batch.copy(topic=topic.copy(closed=false)),config) { _,_,_ -> called=true; response("标题","摘要") }
            fail("Open topic must not be summarized")
        } catch(_: IllegalArgumentException) { }
        assertFalse(called)
    }
    @Test fun longClosedTopicContinuesFromPersistedDraft() = runBlocking {
        val prior=TopicText("系统宕机","已讨论宕机现象")
        val result=TopicSummarySkill.summarize(batch.copy(previous=prior),config) { _,_,body ->
            val content=JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals(prior.summary,content.getJSONObject("previous_summary").getString("summary"))
            assertEquals(1,content.getJSONArray("sources").length())
            val source = content.getJSONArray("sources").getJSONArray(0)
            assertEquals(0L, source.getLong(0))
            assertTrue(source.isNull(1))
            assertEquals(batch.rows.single().text, source.getString(2))
            if (validated(body)) toolResponse("finish", JSONObject()) else response("系统宕机与修复","讨论了宕机现象及修复。")
        }
        assertEquals("系统宕机与修复",result.title)
    }
    @Test fun onlyFinalBatchGetsDisplaySummaryInstructions() = runBlocking {
        for (last in listOf(false, true)) {
            var called = false
            TopicSummarySkill.summarize(
                batch.copy(last = last), config, execution = TaskExecution(commit = { _, _ -> }),
            ) { _, _, body ->
                called = true
                val instructions = body.getString("instructions")
                assertEquals(last, instructions.contains("一至三句展示摘要"))
                assertEquals(!last, instructions.contains("按事项分条的完整累计纪要"))
                response("系统宕机", "讨论了宕机现象。")
            }
            assertTrue(called)
        }
    }
    @Test fun emptyOrOversizedTitleIsRejected() {
        assertThrows(IllegalArgumentException::class.java) { TopicText("","摘要").validate() }
        assertThrows(IllegalArgumentException::class.java) { TopicText("x".repeat(101),"摘要").validate() }
    }
}
