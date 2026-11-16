package com.locusable.admh.capture

import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.application.memory.DailyMemorySummarizer

import com.locusable.admh.ai.AiConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class DailyMemorySummarizerTest {
    private val day=MemoryDay(LocalDate.parse("2026-11-16"),ZoneId.of("Asia/Shanghai"))
    private val batch=DailyMemoryBatch(day,1,day.end,10,1,-1,"",null,
        listOf(MemorySegment("source","s",day.start+1000,day.start+2000,"讨论 MongoDB 修复")),true)
    private fun result(vararg ids: String)=JSONObject().put("title","MongoDB 修复的一天").put("body","## 数据库故障与修复讨论\n\n讨论了数据库故障与修复方案。")
        .put("highlights",JSONArray().put(JSONObject().put("text","讨论数据库修复").put("sources",JSONArray(ids.toList()))))
    private fun response(json: JSONObject)=JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject().put("type","message")
        .put("content",JSONArray().put(JSONObject().put("type","output_text").put("text",json.toString()))))).toString()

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
        val output=DailyMemorySummarizer.summarize(batch,config) { _,_,body ->
            calls++
            val instructions=body.getString("instructions")
            assertTrue(instructions.contains("Markdown 二级标题"))
            assertTrue(instructions.contains("没有固定章节数量和最低字数"))
            assertTrue(instructions.contains("不能推断因果、动机、情绪"))
            val input=JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
            assertEquals("2026-11-16",input.getString("date"))
            assertEquals("Asia/Shanghai",input.getString("timezone"))
            assertEquals("source",input.getJSONArray("sources").getJSONObject(0).getString("id"))
            response(if(calls==1) result("invented") else result("source"))
        }
        assertEquals(2,calls)
        assertEquals("source",output.getJSONArray("highlights").getJSONObject(0).getJSONArray("sources").getString(0))
    }
}
