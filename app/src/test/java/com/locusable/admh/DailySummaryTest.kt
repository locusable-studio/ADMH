package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.domain.memory.MemoryDay
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailySummaryTest {
    private val day = MemoryDay(LocalDate.of(2026, 12, 18), ZoneId.of("Asia/Shanghai"))
    private val entry = JournalBlock("a", day.start, "note", "周末回家", "原定周六回家。", null, setOf("page-id"), false, 3)

    private fun summaryInput(day: MemoryDay, rows: List<JournalBlock>, compact: Boolean = false) = runBlocking {
        var captured: JSONArray? = null
        JournalAgent.writeSummary(day, rows) { input, _ ->
            val first = captured == null
            captured = input
            if (compact && first) throw RequestContextLimitException()
            "summary"
        }
        checkNotNull(captured)
    }

    @Test fun diaryUsesOnlyTitlesAndDescriptionsWithRelatedTopicsTogether() {
        val other = entry.copy(id = "b", title = "午餐", body = "", kind = "todo", done = true)
        val change = entry.copy(id = "c", parent = "a", title = "改签", body = "车票改到了周五。")
        val topic = entry.copy(id = "d", parent = "c", title = "到站", body = "约好在南站见。")
        val input = summaryInput(day, listOf(entry, other, change, topic))
        assertEquals(1, input.length())
        val content = JSONObject(input.getJSONObject(0).getString("content"))
        assertEquals(setOf("date", "journal"), content.keys().asSequence().toSet())
        assertEquals("2026-12-18", content.getString("date"))
        val rows = content.getJSONArray("journal")
        assertEquals(2, rows.length())
        val first = rows.getJSONArray(0)
        assertEquals(3, first.length())
        val child = first.getJSONArray(2).getJSONArray(0)
        assertEquals(change.body, child.getString(1))
        assertEquals(topic.title, child.getJSONArray(2).getJSONArray(0).getString(0))
        assertEquals(2, rows.getJSONArray(1).length())
        assertEquals("", rows.getJSONArray(1).getString(1))
    }

    @Test fun longDayKeepsAllDescriptionsTogetherInTheNormalRequest() {
        val rows = List(20) { entry.copy(id = "r$it", body = "一段日记".repeat(250) + it) }
        val input = summaryInput(day, rows)
        val journal = JSONObject(input.getJSONObject(0).getString("content")).getJSONArray("journal")
        assertEquals(rows.map { it.body }, List(journal.length()) { journal.getJSONArray(it).getString(1) })
    }

    @Test fun contextLimitFallbackRetainsBothTheOriginalPlanAndTheCorrection() {
        val long = entry.copy(body = "原定周六回家。" + "中间讨论".repeat(100) + "最后改签到了周五。")
        val input = summaryInput(day, listOf(long), compact = true)
        val row = JSONObject(input.getJSONObject(0).getString("content")).getJSONArray("journal").getJSONArray(0)
        assertEquals(entry.title, row.getString(0))
        val description = row.getString(1)
        assertTrue(description.startsWith("原定周六回家。"))
        assertTrue(description.endsWith("最后改签到了周五。"))
        assertTrue(description.length < long.body.length)
    }

    @Test fun shortEntriesOverTheLocalLimitAreSplitAndMergedWithoutDroppingEntries() = runBlocking {
        val rows = List(1000) { entry.copy(id = "r$it", title = "记录$it", body = "讨论时间与地点".repeat(30)) }
        val seen = mutableListOf<String>()
        var calls = 0
        val result = JournalAgent.writeSummary(day, rows) { input, _ ->
            calls++
            ResponsesClient.serializeRequest(JSONObject().put("input", input), false, 128000)
            val payload = JSONObject(input.getJSONObject(0).getString("content"))
            if (payload.has("journal")) {
                val journal = payload.getJSONArray("journal")
                repeat(journal.length()) { seen += journal.getJSONArray(it).getString(0) }
                "片段截至${seen.last()}"
            } else payload.getJSONArray("partial_summaries").join(",")
        }
        assertEquals(rows.map { it.title }, seen)
        assertEquals(4, calls)
        assertTrue(result.contains("记录499") && result.contains("记录999"))
    }

    @Test fun oneLargeMeetingCanBeReducedAndMergedEvenWhenLongDraftsOverflow() = runBlocking {
        val rows = listOf(entry) + List(8) { entry.copy(id = "t$it", parent = entry.id, title = "议题$it", body = "内容".repeat(300)) }
        val seen = mutableListOf<String>()
        val result = JournalAgent.writeSummary(day, rows) { input, _ ->
            val payload = JSONObject(input.getJSONObject(0).getString("content"))
            if (payload.has("journal")) {
                val meeting = payload.getJSONArray("journal").getJSONArray(0)
                assertEquals(entry.title, meeting.getString(0))
                val topics = meeting.getJSONArray(2)
                if (topics.length() > 2) throw RequestContextLimitException()
                repeat(topics.length()) { seen += topics.getJSONArray(it).getString(0) }
            } else if (payload.getJSONArray("partial_summaries").toString().length > 600) {
                throw RequestContextLimitException()
            }
            "归纳".repeat(600)
        }
        assertEquals(rows.drop(1).map { it.title }, seen)
        assertEquals("归纳".repeat(600), result)
    }

    @Test fun unrelatedErrorsAreNotTreatedAsContextOverflow() = runBlocking {
        var calls = 0
        try {
            JournalAgent.writeSummary(day, listOf(entry, entry.copy(id = "b"))) { _, _ ->
                calls++
                throw java.io.IOException("offline")
            }
            org.junit.Assert.fail("Failure should propagate")
        } catch (_: java.io.IOException) {
            assertEquals(1, calls)
        }
    }

    @Test fun anIrreducibleLimitDoesNotRepeatTheSameRequest() = runBlocking {
        val payloads = mutableSetOf<String>()
        try {
            JournalAgent.writeSummary(day, listOf(entry, entry.copy(id = "b", title = "改签"))) { input, _ ->
                assertTrue(payloads.add(input.toString()))
                val payload = JSONObject(input.getJSONObject(0).getString("content"))
                if (payload.optJSONArray("journal")?.length() == 1) "一篇短稿" else throw RequestContextLimitException()
            }
            org.junit.Assert.fail("Should defer instead of saving a partial summary")
        } catch (_: RequestContextLimitException) {
            assertEquals(4, payloads.size)
        }
    }

    @Test fun unusuallyLongEditedTitlesRetainBothEndsWhenTheInitialRequestOverflows() = runBlocking {
        val row = entry.copy(title = "原计划" + "𠀀".repeat(800) + "已经取消", body = "")
        var calls = 0
        val result = JournalAgent.writeSummary(day, listOf(row)) { input, _ ->
            calls++
            if (calls == 1) throw RequestContextLimitException()
            JSONObject(input.getJSONObject(0).getString("content")).getJSONArray("journal").getJSONArray(0).getString(0)
        }
        assertEquals(2, calls)
        assertTrue(result.length <= 240 && result.startsWith("原计划") && result.endsWith("已经取消"))
        assertTrue(Charsets.UTF_8.newEncoder().canEncode(result))
    }

    @Test fun openingAndBodyPreserveMarkdownAcrossStorage() {
        val body = """
            ## 回家之前

            - [x] **改签**
            - [ ] 带上 `相机`
              - 备用电池

            > 爸爸说周五见。

            ---

            | 车次 | 到站 |
            | --- | ---: |
            | G1 | 17:30 |

            1. [车票](https://example.org/ticket)
            2. ![站台](https://example.org/station.png)

            ```kotlin
            val day = "Friday"
            ```
        """.trimIndent()
        val summary = DailySummary.fromFields("# 回家的 **车票**", "> ~~周六~~ **周五**就能回家了。", body)
        assertEquals("回家的 **车票**", summary.title)
        assertEquals("~~周六~~ **周五**就能回家了。", summary.abstract)
        assertEquals(body, summary.body)
        assertEquals(summary, DailySummary.parse(summary.markdown()))
        assertEquals("# 回家的 **车票**\n\n> ~~周六~~ **周五**就能回家了。", summary.markdown(preview = true))
    }

    @Test fun formattingInsideLegacyLabelsAndIndentedCodeIsPreserved() {
        val converted = DailySummary.parse("**标题：** 回家的 **车票**\n**摘要**：*周五*见。\n**正文：**\n\n    a = 1\n    b = 2")
        assertEquals(DailySummary("回家的 **车票**", "*周五*见。", "    a = 1\n    b = 2"), converted)
        assertEquals(converted, DailySummary.parse(converted.markdown()))
    }

    @Test fun boldLegacyFieldsAndStandaloneLabelsKeepThePreviewHierarchy() {
        val old = DailySummary.parse("**标题：一天**\n\n**摘要：开会**\n\n**正文**\n\n已经讨论的**内容**")
        assertEquals(DailySummary("一天", "开会", "已经讨论的**内容**"), old)
        assertEquals(old, DailySummary.parse(old.markdown()))
        val separate = DailySummary.parse("**Title**\nFriday\n\n**Summary**\nA **plan**\n\n**Body**\nNext.")
        assertEquals(DailySummary("Friday", "A **plan**", "Next."), separate)
        val inline = DailySummary.parse("**标题** 开会\n**摘要** 约好时间\n**正文** 周三")
        assertEquals(DailySummary("开会", "约好时间", "周三"), inline)
        assertEquals("周三", DailySummary.parse("**正文**周三").body)
        assertEquals("Next.", DailySummary.parse("**Body** Next.").body)
        assertEquals("**保留强调**", DailySummary.parse("# **保留强调**\n\n> 内容").title)
    }

    @Test fun markdownDraftIsAcceptedOnFirstCallWithoutQueryingTranscripts() = runBlocking {
        var calls = 0
        val input = summaryInput(day, listOf(entry.copy(body = "原定周六回家，车票改到了周五。")))
        val output = runTaskAgent(AiConfig(model = "test"), input, JournalAgent.summaryTool(), request = { _, _, request ->
            val tools = request.getJSONArray("tools")
            assertEquals(1, tools.length())
            assertEquals("summarize_journal", tools.getJSONObject(0).getString("name"))
            calls++
            val body = "## 返程\n\n- [x] 改签\n\n08:30 购票\n17:30 到站"
            val args = JSONObject().put("title", "回家的车票").put("abstract", "周五就能回家了。").put("body", body)
            val call = JSONObject().put("type", "function_call").put("call_id", "draft-$calls")
                .put("name", "summarize_journal").put("arguments", args.toString())
            JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
        })
        assertEquals(1, calls)
        assertEquals("# 回家的车票\n\n> 周五就能回家了。\n\n## 返程\n\n- [x] 改签\n\n08:30 购票\n17:30 到站", output)
    }

    @Test fun oldLabelsBecomeMarkdown() {
        val summary = DailySummary.parse("**标题：** 周五计划\n\n**摘要**：确认排期。\n\n**正文：**\n## 安排\n\n- 发原型")
        assertEquals("# 周五计划\n\n> 确认排期。", summary.markdown(preview = true))
        assertEquals("# 周五计划\n\n> 确认排期。\n\n## 安排\n\n- 发原型", summary.markdown())
    }

    @Test fun markdownPreservesParagraphsAndQuotes() {
        val summary = DailySummary("Friday", "First line\nSecond line", "## Next\n\n**Send** the draft.")
        assertEquals(summary, DailySummary.parse(summary.markdown()))
    }

    @Test fun plainJournalEntryRetainsAllTextInDetail() {
        val text = "早晨出门，傍晚回家。".repeat(20)
        val summary = DailySummary.parse(text)
        assertEquals(text, summary.markdown())
        assertEquals(text.take(120) + "…", summary.markdown(preview = true))
    }
}
