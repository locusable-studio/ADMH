package com.locusable.admh

import com.locusable.admh.ui.memory.previewText
import org.junit.Assert.*
import org.junit.Test

class JournalPreviewTest {
    @Test fun previewsRemoveFormattingOnlyForAnswers() {
        val answer = "## 议题\n\n- **进展**\n> 查看[记录](https://example.org)"
        assertEquals("议题 进展 查看记录", previewText(answer, "进展", markdown = true))
        assertEquals("**草稿**", previewText("**草稿**", "草稿"))
    }

    @Test fun lateMatchesKeepTheirContextAndWholeUnicodeCharacters() {
        val source = "开头𠮷" + "中".repeat(11) + "ADMH 的日历"
        assertEquals("…𠮷" + "中".repeat(11) + "ADMH 的日历", previewText(source, "admh"))
        assertEquals(source, previewText(source, ""))
    }
}
