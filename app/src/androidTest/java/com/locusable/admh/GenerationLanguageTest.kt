package com.locusable.admh

import android.app.LocaleManager
import android.os.LocaleList
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.DailySummaryAgent
import com.locusable.admh.domain.memory.DailyMemoryBatch
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GenerationLanguageTest {
    @Test @SdkSuppress(minSdkVersion = 33)
    fun englishAppLanguageOverridesChineseSourceInRootAndSkill() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = context.getSystemService(LocaleManager::class.java)
        val previous = manager.applicationLocales
        manager.applicationLocales = LocaleList.forLanguageTags("en")
        try {
            assertEquals("en", AppLanguage.locale().language)
            val day = MemoryDay(LocalDate.parse("2026-11-17"), ZoneId.of("Asia/Shanghai"))
            val batch = DailyMemoryBatch(day,1,day.end,1,1,-1,"",null,
                listOf(MemorySegment("source","s",day.start+1000,day.start+2000,"讨论数据库修复")),true)
            var calls = 0
            fun reply(name: String, arguments: JSONObject): String = JSONObject().put("status","completed")
                .put("output", JSONArray().put(JSONObject().put("type","function_call").put("name",name)
                    .put("call_id",UUID.randomUUID().toString()).put("arguments",arguments.toString()))).toString()
            val result = DailySummaryAgent.summarize(batch, AiConfig("https://example.test/v1","test","scripted",true)) { _, _, request ->
                assertTrue(request.getString("instructions").contains("Output language: en"))
                when (++calls) {
                    1 -> reply("skill",JSONObject().put("name","summarize_day"))
                    2 -> {
                        val input = request.getJSONArray("input")
                        val loaded = (0 until input.length()).map { input.getJSONObject(it) }
                            .filter { it.optString("type") == "function_call_output" }
                            .map { JSONObject(it.getString("output")) }.first { it.has("name") }
                        assertTrue(loaded.getString("content").contains("Output language: en"))
                        reply("summarize_day",JSONObject().put("title","Database recovery")
                            .put("body","Early morning discussion covered database recovery.").put("highlights",JSONArray()))
                    }
                    else -> reply("finish",JSONObject())
                }
            }
            assertEquals(3,calls)
            assertEquals("Database recovery",result.getString("title"))
        } finally { manager.applicationLocales = previous }
    }
}
