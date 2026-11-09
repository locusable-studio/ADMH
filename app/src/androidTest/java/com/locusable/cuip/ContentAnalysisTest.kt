package com.locusable.cuip

import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.data.RecordingStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.OffsetDateTime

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
        assertEquals(3, com.locusable.cuip.speech.resolvedRecordColor(0, "ledger"))
        assertEquals(8, com.locusable.cuip.speech.resolvedRecordColor(8, "ledger"))
    }
    @Test fun ambiguousPastOrInventedTimeNeverSchedules() {
        val now = OffsetDateTime.parse("2026-11-07T10:00:00+08:00").toInstant().toEpochMilli()
        fun extract(due: String?, phrase: String, confirm: Boolean = false) = ContentAnalysis.parseExtraction(
            JSONObject().put("content", "提醒用户：明天上午九点买牛奶").put("due_at", due ?: JSONObject.NULL)
                .put("time_phrase", phrase).put("needs_confirmation", confirm).toString(), "明天上午九点提醒我买牛奶", now)
        val scheduled = extract("2026-11-08T09:00:00+08:00", "明天上午九点")
        assertEquals("明天上午九点买牛奶", scheduled.content)
        assertNotNull(scheduled.dueAt)
        assertNull(extract("2026-11-08T09:00:00+08:00", "今天下午").dueAt)
        assertNull(extract("2026-11-06T09:00:00+08:00", "明天上午九点").dueAt)
        assertNull(extract("2026-11-08T09:00:00", "明天上午九点").dueAt)
        assertNull(extract(null, "").dueAt)
        assertNull(extract("2026-11-08T09:00:00+08:00", "明天上午九点", true).dueAt)
    }
    @Test fun missingTimeDefaultsToLocalNoon() {
        fun millis(value: String) = OffsetDateTime.parse(value).toInstant().toEpochMilli()
        fun extract(now: String, phrase: String = "", due: String? = null) = ContentAnalysis.parseExtraction(
            JSONObject().put("content", "买牛奶").put("due_at", due ?: JSONObject.NULL)
                .put("time_phrase", phrase).put("default_noon", true).put("needs_confirmation", false).toString(),
            "明天买牛奶", millis(now), "Asia/Shanghai").dueAt
        assertEquals(millis("2026-11-07T12:00:00+08:00"), extract("2026-11-07T10:00:00+08:00"))
        assertEquals(millis("2026-11-08T12:00:00+08:00"), extract("2026-11-07T12:00:00+08:00"))
        assertEquals(millis("2026-11-08T12:00:00+08:00"), extract("2026-11-07T14:00:00+08:00", "明天", "2026-11-08T09:00:00+08:00"))
        assertNull(extract("2026-11-09T14:00:00+08:00", "明天", "2026-11-08T12:00:00+08:00"))
    }
    @Test fun itemExtractionRequiresSourceEvidenceAndPreservesUnknownLocation()
 {
        val original = "护照放在床头柜，钥匙的位置没说。"
        val parsed = ContentAnalysis.parseItems("""{"items":[{"name":"护照","location":"床头柜"},{"name":"钥匙","location":""}]}""", original)
        assertEquals(2, parsed.size)
        assertEquals("", parsed[1].location)
        assertTrue(ContentAnalysis.parseItems("""{"items":[]}""", original).isEmpty())
        for (bad in listOf("""{"items":[{"name":"护照","location":"保险箱"}]}""",
            """{"items":[{"name":true,"location":"床头柜"}]}""")) {
            assertTrue(runCatching { ContentAnalysis.parseItems(bad, original) }.isFailure)
        }
        assertEquals("item", ContentAnalysis.parseCategory("""{"answers":{"category":{"choice":"item"}}}"""))
    }

    @Test fun configurableDefaultsPreserveExplicitDatesAndTimes() {
        val defaults = com.locusable.cuip.reminders.ReminderDefaults(com.locusable.cuip.reminders.DefaultReminderDay.TOMORROW, 570)
        val now = java.time.OffsetDateTime.parse("2026-11-08T10:00:00+08:00").toInstant().toEpochMilli()
        fun parse(body: String, text: String) = ContentAnalysis.parseExtraction(body, text, now, "Asia/Shanghai", defaults).dueAt
        assertEquals(java.time.OffsetDateTime.parse("2026-11-09T09:30:00+08:00").toInstant().toEpochMilli(),
            parse("""{"content":"充电","due_at":null,"time_phrase":"","default_time":true,"date_missing":true,"needs_confirmation":false}""", "提醒我充电"))
        assertEquals(java.time.OffsetDateTime.parse("2026-11-08T18:00:00+08:00").toInstant().toEpochMilli(),
            parse("""{"content":"充电","due_at":"2026-11-08T18:00:00+08:00","time_phrase":"今天18点","default_time":false,"date_missing":false,"needs_confirmation":false}""", "今天18点提醒我充电"))
        assertEquals(java.time.OffsetDateTime.parse("2026-11-09T18:00:00+08:00").toInstant().toEpochMilli(),
            parse("""{"content":"充电","due_at":"2026-11-08T18:00:00+08:00","time_phrase":"18点","default_time":false,"date_missing":true,"needs_confirmation":false}""", "18点提醒我充电"))
    }

    @Test fun extractionUsesRecordingTimeAndZone() {
        val request = ContentAnalysis.extractionRequest(AiConfig(model = "general"), "十分钟后提醒喝水", 0, "Asia/Shanghai")
        assertTrue(request.getString("instructions").contains("1970-01-01T08:00+08:00"))
        assertFalse(request.getBoolean("store"))
    }
    @Test fun staleAnalysisCannotOverwriteManualEditOrResurrectDeletedRecord() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = RecordingStore.save(context, floatArrayOf(0.1f), "并发保存测试")!!
        try {
            assertTrue(RecordingStore.update(context, id, 0) { it.put("category", "todo").put("aiState", "ready").put("reminderState", "needs_time") })
            assertFalse(RecordingStore.update(context, id, 0) { it.put("category", "note") })
            assertEquals("todo", RecordingStore.get(context, id)!!.category)
            RecordingStore.delete(context, id)
            assertFalse(RecordingStore.update(context, id) { it.put("category", "todo") })
            assertNull(RecordingStore.get(context, id))
        } finally { RecordingStore.delete(context, id) }
    }
}
