package com.locusable.admh.capture

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.DailySummaryAgent
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DailyMemorySummarizerTest {
    private val day=MemoryDay(LocalDate.parse("2026-11-16"),ZoneId.of("Asia/Shanghai"))
    private val batch=DailyMemoryBatch(day,1,day.end,10,1,-1,"",null,
        listOf(MemorySegment("source","s",day.start+1000,day.start+2000,"讨论 MongoDB 修复")),true)
    private fun result(vararg ids: String)=JSONObject().put("title","MongoDB 修复的一天").put("body","这一天的讨论围绕数据库故障展开。\n\n随后，交流逐步转向修复方案。")
        .put("highlights",JSONArray().put(JSONObject().put("text","讨论数据库修复").put("sources",JSONArray(ids.toList()))))
    private fun response(json: JSONObject) = toolResponse("summarize_day", json)

    @Test fun inventedSourceAndModelSuppliedTimesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch,result("invented")) }
        val json=result("source")
        json.getJSONArray("highlights").getJSONObject(0).put("started_at",0)
        assertThrows(Exception::class.java) { com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch,json) }
    }
    @Test fun laterBatchCanRetainEarlierHighlights() {
        val previous=result("earlier")
        com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch.copy(previous=previous),result("earlier","source"))
    }
    @Test fun dayWithNoHighlightsStillHasAnHonestShortSummary() {
        val json=result("source").put("highlights",JSONArray())
        com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch,json)
    }
    @Test fun summaryIncludesRawEvidenceEvenWhenTopicHasNotClosed() = runBlocking {
        var calls=0
        val config=AiConfig("https://example.test/v1","test","scripted",true)
        val output=DailySummaryAgent.summarize(batch,config) { _,_,body ->
            calls++
if (calls == 1) return@summarize toolResponse("skill", JSONObject().put("name", "summarize_day"))
val messages = body.getJSONArray("input")
val loaded = (0 until messages.length()).map { messages.getJSONObject(it) }
    .filter { it.optString("type") == "function_call_output" }
    .map { JSONObject(it.getString("output")) }.first { it.has("name") }
val instructions = loaded.getString("content")

            assertTrue(instructions.contains("body 只使用连贯的自然段"))
            assertTrue(instructions.contains("没有固定章节数量和最低字数"))
            assertTrue(instructions.contains("不能推断因果、动机、情绪"))
            val input=JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals("2026-11-16",input.getString("date"))
            assertEquals("Asia/Shanghai",input.getString("timezone"))
            assertEquals("source",input.getJSONArray("sources").getJSONObject(0).getString("id"))
            if (validated(body)) toolResponse("finish", JSONObject()) else response(if(calls==2) result("invented") else result("source"))
        }
        assertEquals(4,calls)
        assertEquals("source",output.getJSONArray("highlights").getJSONObject(0).getJSONArray("sources").getString(0))
    }

    @Test fun markdownHeadingsAreRejected() {
        for (body in listOf("## 数据库\n讨论修复。", "数据库\n===\n讨论修复。")) {
            assertThrows(IllegalArgumentException::class.java) {
                com.locusable.admh.domain.memory.DailySummaryValidation.validate(batch, result("source").put("body", body))
            }
        }
    }

    @Test fun wholeDayCardsAndTopicsAreIncludedAlongsideCurrentDetails() = runBlocking {
        val overview = JSONObject().put("cards", JSONArray().put(JSONObject().put("id", "card-morning").put("text", "下午提交材料")))
            .put("topics", JSONArray().put(JSONObject().put("id", "topic-evening").put("summary", "晚间讨论修复方案")))
        val config = AiConfig("https://example.test/v1", "test", "scripted", true)
        val output = DailySummaryAgent.summarize(batch.copy(overview = overview), config) { _, _, body ->
            val data = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals("card-morning", data.getJSONObject("day_overview").getJSONArray("cards").getJSONObject(0).getString("id"))
            assertEquals("topic-evening", data.getJSONObject("day_overview").getJSONArray("topics").getJSONObject(0).getString("id"))
            assertEquals("source", data.getJSONArray("sources").getJSONObject(0).getString("id"))
            if (validated(body)) toolResponse("finish", JSONObject()) else response(result("source"))
        }
        assertFalse(output.getString("body").contains("##"))
    }
}
