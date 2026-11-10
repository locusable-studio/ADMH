package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.domain.card.CardExtractionParser
import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContentAnalysisTest {
    @Test fun onlySupportedCategoriesAreAccepted() {
        assertEquals("todo", ContentAnalysis.parseCategory("""{"answers":{"category":{"choice":"todo"}}}"""))
        assertTrue(runCatching { ContentAnalysis.parseCategory("""{"answers":{"category":{"choice":"unknown"}}}""") }.isFailure)
        val request = ContentAnalysis.classificationRequest(AiConfig(model = "decision"), "买牛奶")
        assertEquals("choice", request.getJSONObject("questions").getJSONObject("category").getString("type"))
    }
    @Test fun otherFallsBackAndDecisionMetricsArePreserved() {
        val decision = ContentAnalysis.parseDecision("""{"answers":{"category":{"type":"choice","choice":"other","confidence":0.8,"probabilities":{"note":0.1,"todo":0.05,"item":0.05,"other":0.8}}}}""")
        assertEquals("note", decision.category)
        assertEquals("other", decision.toJson().getString("choice"))
        assertEquals(0.8, decision.confidence!!, 0.0001)
        assertEquals(4, decision.probabilities.size)
        assertNull(ContentAnalysis.parseDecision("""{"answers":{"category":{"choice":"note"}}}""").confidence)
        for (value in listOf("-0.1", "1.1", "\"0.8\"")) {
            assertTrue(runCatching { ContentAnalysis.parseDecision("""{"answers":{"category":{"choice":"item","confidence":$value}}}""") }.isFailure)
        }
        val request = ContentAnalysis.classificationRequest(AiConfig(model = "decision"), "输入")
        assertEquals(setOf("note", "todo", "item", "ledger", "measurement", "other"),
            request.getJSONObject("questions").getJSONObject("category").getJSONObject("criteria").keys().asSequence().toSet())
    }
    @Test fun ledgerDecisionPreservesCategoryAndProbabilities() {
        val decision = ContentAnalysis.parseDecision("""{"answers":{"category":{"choice":"ledger","confidence":0.9,"probabilities":{"ledger":0.9,"note":0.1}}}}""")
        assertEquals("ledger", decision.category)
        assertEquals(0.9, decision.probabilities.getValue("ledger"), 0.0001)
        assertEquals("ledger", decision.toJson().getString("choice"))
        val request = ContentAnalysis.classificationRequest(AiConfig(model = "decision"), "午饭花了30元")
        assertTrue(request.getJSONObject("questions").getJSONObject("category").getJSONObject("criteria").has("ledger"))
        assertEquals(3, com.locusable.cuip.domain.card.resolvedRecordColor(0, "ledger"))
        assertEquals(8, com.locusable.cuip.domain.card.resolvedRecordColor(8, "ledger"))
    }
    @Test fun ambiguousPastOrInventedTimeNeverSchedules() {
        val now = OffsetDateTime.parse("2026-11-07T10:00:00+08:00").toInstant().toEpochMilli()
        fun extract(due: String?, phrase: String, confirm: Boolean = false) = CardExtractionParser.parseExtraction(
            JSONObject().put("content", "提醒用户：明天上午九点买牛奶").put("due_at", due ?: JSONObject.NULL)
                .put("time_phrase", phrase).put("time_complete", true).put("needs_confirmation", confirm).toString(), "明天上午九点提醒我买牛奶", now)
        val scheduled = extract("2026-11-08T09:00:00+08:00", "明天上午九点")
        assertEquals("明天上午九点买牛奶", scheduled.content)
        assertNotNull(scheduled.dueAt)
        assertNull(extract("2026-11-08T09:00:00+08:00", "今天下午").dueAt)
        assertNull(extract("2026-11-06T09:00:00+08:00", "明天上午九点").dueAt)
        assertNull(extract("2026-11-08T09:00:00", "明天上午九点").dueAt)
        assertNull(extract(null, "").dueAt)
        assertNull(extract("2026-11-08T09:00:00+08:00", "明天上午九点", true).dueAt)
    }
    @Test fun timeEvidenceCanSpanTurnsButCannotInventQuotes() {
        val now = OffsetDateTime.parse("2026-11-09T10:00:00+08:00").toInstant().toEpochMilli()
        val evidence = JSONObject().put("date", org.json.JSONArray(listOf("明天")))
            .put("time", org.json.JSONArray(listOf("下午三点"))).put("relative", org.json.JSONArray())
        val data = JSONObject().put("content", "取快递").put("due_at", "2026-11-10T15:00:00+08:00")
            .put("time_evidence", evidence).put("time_complete", true).put("needs_confirmation", false)
        for (source in listOf("明天提醒我取快递\n下午三点", "下午三点提醒我取快递\n明天")) {
            assertNotNull(CardExtractionParser.parseExtraction(data.toString(), source, now).dueAt)
        }
        val invalid = CardExtractionParser.parseExtraction(data.toString(), "明天取快递", now)
        assertNull(invalid.dueAt)
        assertTrue(invalid.repairIssue.isNotBlank())
        evidence.put("time", org.json.JSONArray())
        data.put("time_complete", false).put("needs_confirmation", true)
        val missing = CardExtractionParser.parseExtraction(data.toString(), "明天取快递", now)
        assertNull(missing.dueAt)
        assertEquals("", missing.repairIssue)
    }

    @Test fun incompleteTimeNeverUsesDefaults() {
        val now = OffsetDateTime.parse("2026-11-07T10:00:00+08:00").toInstant().toEpochMilli()
        for ((source, phrase) in listOf("明天提醒我开车" to "明天", "下午三点提醒我开车" to "下午三点", "提醒我开车" to "")) {
            val body = JSONObject().put("content", "开车").put("due_at", "2026-11-08T12:00:00+08:00")
                .put("time_phrase", phrase).put("time_complete", false).put("needs_confirmation", false)
            val result = CardExtractionParser.parseExtraction(body.toString(), source, now)
            assertNull(result.dueAt)
            assertTrue(result.needsConfirmation)
            body.remove("time_complete")
            assertNull(CardExtractionParser.parseExtraction(body.toString(), source, now).dueAt)
        }
    }

    @Test fun itemExtractionRequiresSourceEvidenceAndPreservesUnknownLocation()
 {
        val original = "护照放在床头柜，钥匙的位置没说。"
        val parsed = CardExtractionParser.parseItems("""{"items":[{"name":"护照","location":"床头柜"},{"name":"钥匙","location":""}]}""", original)
        assertEquals(2, parsed.size)
        assertEquals("", parsed[1].location)
        assertTrue(CardExtractionParser.parseItems("""{"items":[]}""", original).isEmpty())
        for (bad in listOf("""{"items":[{"name":"护照","location":"保险箱"}]}""",
            """{"items":[{"name":true,"location":"床头柜"}]}""")) {
            assertTrue(runCatching { CardExtractionParser.parseItems(bad, original) }.isFailure)
        }
        assertEquals("item", ContentAnalysis.parseCategory("""{"answers":{"category":{"choice":"item"}}}"""))
    }

    @Test fun explicitAndRelativeTimesRemainSupported() {
        val now = OffsetDateTime.parse("2026-11-07T10:00:00+08:00").toInstant().toEpochMilli()
        for ((phrase, due) in listOf("明天下午三点" to "2026-11-08T15:00:00+08:00", "十分钟后" to "2026-11-07T10:10:00+08:00")) {
            val body = JSONObject().put("content", "开车").put("due_at", due).put("time_phrase", phrase)
                .put("time_complete", true).put("needs_confirmation", false)
            val result = CardExtractionParser.parseExtraction(body.toString(), "${phrase}提醒我开车", now)
            assertEquals(OffsetDateTime.parse(due).toInstant().toEpochMilli(), result.dueAt)
            assertFalse(result.needsConfirmation)
        }
    }

    @Test fun extractionUsesRecordingTimeAndZone() {
        val request = ContentAnalysis.extractionRequest(AiConfig(model = "general"), "十分钟后提醒喝水", 0, "Asia/Shanghai")
        assertTrue(request.getString("instructions").contains("1970-01-01T08:00+08:00"))
        assertFalse(request.getBoolean("store"))
    }
    @Test fun staleAnalysisCannotOverwriteManualEditOrResurrectDeletedRecord() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(0.1f), "并发保存测试")!!
        try {
            assertTrue(CardRepository.update(context, id, 0) { it.put("category", "todo").put("aiState", "ready").put("reminderState", "needs_time") })
            assertFalse(CardRepository.update(context, id, 0) { it.put("category", "note") })
            assertEquals("todo", CardRepository.get(context, id)!!.category)
            CardRepository.delete(context, id)
            assertFalse(CardRepository.update(context, id) { it.put("category", "todo") })
            assertNull(CardRepository.get(context, id))
        } finally { CardRepository.delete(context, id) }
    }
}
