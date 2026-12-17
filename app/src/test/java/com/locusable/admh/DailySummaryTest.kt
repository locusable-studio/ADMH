package com.locusable.admh

import com.locusable.admh.domain.memory.DailySummary
import org.junit.Assert.assertEquals
import org.junit.Test

class DailySummaryTest {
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
