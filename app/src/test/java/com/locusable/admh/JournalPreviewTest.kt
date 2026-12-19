package com.locusable.admh

import com.locusable.admh.ui.memory.previewText
import com.locusable.admh.ui.memory.summaryPreview
import com.locusable.admh.ui.assistant.summaryImage
import androidx.compose.ui.text.font.FontWeight
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.MarkdownParser
import org.junit.Assert.*
import org.junit.Test

class JournalPreviewTest {
    @Test fun dailyPreviewKeepsEmphasisWithoutNestedTapTargets() {
        val preview = summaryPreview("**周五**去[南站](https://example.org/tickets)，带上 *相机* 和 ~~伞~~。")
        assertEquals("周五去南站，带上 相机 和 伞。", preview.text)
        assertTrue(preview.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start == 0 && it.end == 2 })
        assertTrue(preview.getLinkAnnotations(0, preview.length).isEmpty())
        assertEquals("站台", summaryPreview("![站台](https://example.org/station.png)").text)
    }

    @Test fun imagePreviewReadsOnlyExplicitHttpsDestinations() {
        fun parse(url: String) = "![站台]($url)".let { source ->
            val tree = MarkdownParser(GFMFlavourDescriptor()).buildMarkdownTreeFromString(source)
            val image = tree.children.first().children.first { it.type == MarkdownElementTypes.IMAGE }
            image.summaryImage(source, null)
        }
        val image = parse("https://example.org/photo.png")
        assertEquals("站台", image?.caption)
        assertEquals("example.org", image?.uri?.host)
        assertNull(parse("file:///test.png"))
        assertNull(parse("content://example.org/picture"))
        assertNull(parse("https://user@example.org/photo.png"))
    }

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
