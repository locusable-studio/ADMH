package com.locusable.admh

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.sp
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.data.memory.JournalTask
import com.locusable.admh.data.memory.forDisplay
import com.locusable.admh.ui.memory.TranscriptEntities
import com.locusable.admh.ui.memory.journalDisplay
import com.locusable.admh.ui.memory.summaryDisplay
import com.locusable.admh.ui.memory.outsidePreview
import com.locusable.admh.ui.memory.preview
import org.junit.Assert.*
import org.junit.Test

class JournalPageLinksTest {
    private val person = JournalPage("person", "康明", "", aliases = listOf("小康", "Ann"))
    private val project = JournalPage("project", "小康计划", "")
    private val place = JournalPage("place", "杭州", "")
    private val pages = listOf(person, project, place)

    @Test fun taskSearchResolvesEachFieldsOwnPagesAndExplainsBodyMatches() {
        val task = JournalTask("todo", 1, "联系小康", "交付样张给 Ann", "[[小康]]的项目", 0, false)
        val shown = task.forDisplay(pages, pages, "康明的项目")!!
        assertEquals("联系康明", shown.title)
        assertEquals("康明的项目", shown.eventTitle)
        assertNull(shown.matchExcerpt)
        assertEquals("交付样张给 康明", task.forDisplay(pages, pages, "样张")!!.matchExcerpt)
        assertEquals("联系小康", task.forDisplay(pages, pages, "小康")!!.matchExcerpt)
        assertNull(task.forDisplay(emptyList(), pages, "联系康明"))
        assertNull(task.forDisplay(pages, emptyList(), "康明的项目"))
        assertNull(task.copy(eventTitle = null).forDisplay(pages, emptyList(), "样张")!!.matchExcerpt)
        assertNull(task.forDisplay(pages, pages, "不存在"))
        assertEquals("联系小康", task.title)
    }

    @Test fun transcriptLinksPreserveEverySpokenCharacterAndPreferTheLongestEntity() {
        val text = "小 康说小康计划在杭州，Annie 和 ANN 一起去。"
        val display = TranscriptEntities(pages).display(text)
        assertEquals(text, display.text)
        assertEquals(listOf("person", "project", "place", "person"), display.links.map { it.item.id })
        assertEquals(listOf("小 康", "小康计划", "杭州", "ANN"), display.links.map { text.substring(it.start, it.end) })
        val opened = mutableListOf<String>()
        val hint = SpanStyle(color = Color.Gray, fontSize = 12.sp)
        val styled = display.linked(AnnotatedString(text), SpanStyle(), hint, opened::add)
        assertEquals("小 康（康明）说小康计划在杭州，Annie 和 ANN（康明） 一起去。", styled.text)
        val links = styled.getLinkAnnotations(0, styled.length)
        assertEquals(listOf("小 康（康明）", "小康计划", "杭州", "ANN（康明）"),
            links.map { styled.text.substring(it.start, it.end) })
        assertEquals(listOf("（康明）", "（康明）"), styled.spanStyles.filter { it.item == hint }
            .map { styled.text.substring(it.start, it.end) })
        for (range in links) {
            val link = range.item as LinkAnnotation.Clickable
            link.linkInteractionListener!!.onClick(link)
        }
        assertEquals(listOf("page/person", "page/project", "page/place", "page/person"), opened)
    }

    @Test fun transcriptHintsDoNotDuplicatePrimaryNamesOrExistingAnnotations() {
        val index = TranscriptEntities(pages + JournalPage("app", "ADMH", ""))
        for (text in listOf("康明在杭州", "康 明和 admh", "小康（康明）", "小康(康明)")) {
            val styled = index.display(text).linked(AnnotatedString(text), SpanStyle(), SpanStyle()) {}
            assertEquals(text, styled.text)
        }
    }

    @Test fun transcriptSearchHighlightStaysOnSpokenTextAcrossAndAfterAliasHints() {
        val text = "小康去杭州，Ann回家"
        val highlight = SpanStyle(background = Color.Yellow)
        val styled = buildAnnotatedString {
            append(text)
            addStyle(highlight, 0, 5)
            addStyle(highlight, text.length - 2, text.length)
        }
        val display = TranscriptEntities(pages).display(text)
        val linked = display.linked(styled, SpanStyle(), SpanStyle(fontSize = 12.sp)) {}
        assertEquals("小康（康明）去杭州，Ann（康明）回家", linked.text)
        assertEquals("小康去杭州回家", linked.spanStyles.filter { it.item == highlight }
            .joinToString("") { linked.text.substring(it.start, it.end) })
        assertEquals(text, display.text)
    }

    @Test fun transcriptNeverAttributesGenericAmbiguousOrExcludedNames() {
        val duplicate = JournalPage("other", "小康", "杭州")
        val index = TranscriptEntities(pages + duplicate + JournalPage("generic", "本人", ""))
        assertTrue(index.display("本人找小康，没见到 Annie").links.isEmpty())
        assertTrue(index.display("小康计划在杭州", setOf("place", "project")).links.isEmpty())
        assertEquals("person", index.display("Ann").links.single().item.id)
    }

    private fun render(text: String, pages: List<JournalPage> = this.pages, go: (String) -> Unit = {}) =
        text.journalDisplay(pages).let { it.linked(AnnotatedString(it.text), TextLinkStyles(), go) }

    @Test fun summaryAliasesChangeTheProseWithoutRewritingCodeOrUrls() {
        val body = "# [[小康]]\n\n**小康**发来[行程](https://example.org/Ann)。\n\n`Ann`\n\n```\n[[小康]]\n```"
        assertEquals("# 康明\n\n**康明**发来[行程](https://example.org/Ann)。\n\n`Ann`\n\n```\n[[小康]]\n```",
            body.summaryDisplay(listOf(person)))
    }

    @Test fun renamingOnlyAffectsVisibleTextInReferenceLinksAndImages() {
        val source = "小康给了[小康的行程][小康]和![站台][小康]。\n\n[小康]: https://example.org/Ann"
        assertEquals("康明给了[康明的行程][小康]和![站台][小康]。\n\n[小康]: https://example.org/Ann",
            source.summaryDisplay(listOf(person)))
        assertEquals("康明和康明", "[[小康]]和小康".summaryDisplay(listOf(person)))
        val definition = "\n\n[小康]: https://example.org/Ann"
        assertEquals("[康明][小康]和![康明][小康]及康明" + definition,
            ("[小康]和![小康][]及[[小康]]" + definition).summaryDisplay(listOf(person)))
    }

    @Test fun aliasesShowCurrentNamesAndPreserveClickOffsetsAndWordBoundaries() {
        val routes = mutableListOf<String>()
        val text = render("[[小康]]提到小康计划，康明和ANN，JoAnn") { routes.add(it) }
        assertEquals("康明提到小康计划，康明和康明，JoAnn", text.text)
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(listOf("康明", "小康计划", "康明", "康明"), links.map { text.text.substring(it.start, it.end) })
        for (range in links) {
            val link = range.item as LinkAnnotation.Clickable
            link.linkInteractionListener!!.onClick(link)
        }
        assertEquals(listOf("page/person", "page/project", "page/person", "page/person"), routes)
    }

    @Test fun repeatedRenamesKeepOtherLinksAfterLongerAndShorterNames() {
        val source = "小康联系Ann去杭州"
        val page = person.copy(name = "康明老师")
        val text = render(source, listOf(page, place))
        assertEquals("康明老师联系康明老师去杭州", text.text)
        assertEquals(listOf("康明老师","康明老师","杭州"), text.getLinkAnnotations(0,text.length)
            .map { text.text.substring(it.start,it.end) })
        assertEquals("小康联系Ann去杭州",source)
    }

    @Test fun journalPreviewUsesTheCurrentLinkedPagesAndKeepsClickOffsets() {
        val block = JournalBlock("entry", 1000, "note", "[[小康]]讨论安排", "Ann去杭州，Annie没去",
            null, setOf("person", "missing"), false, 0)
        val preview = block.preview(pages.associateBy { it.id })
        val folded = block.preview(pages.associateBy { it.id }, showBody = false)
        assertEquals(preview.title, folded.title)
        assertTrue(folded.body.text.isEmpty() && folded.body.links.isEmpty())
        assertEquals(listOf(person), preview.pages)
        assertEquals("康明讨论安排", preview.title.text)
        assertEquals("康明去杭州，Annie没去", preview.body.text)
        assertEquals(listOf(AnnotatedString.Range(person.id, 0, 2)), preview.body.links)
        val renamed = block.preview(mapOf(person.id to person.copy(name = "康明老师")))
        assertEquals("康明老师讨论安排", renamed.title.text)
        assertEquals(4, renamed.body.links.single().end)
        val unlinked = block.preview(emptyMap())
        assertEquals("小康讨论安排", unlinked.title.text)
        assertEquals(block.body, unlinked.body.text)
        assertTrue(unlinked.body.links.isEmpty())
    }

    @Test fun onlyLinkedPagesWithoutAFullyVisibleMentionNeedAnExtraTarget() {
        val title = render("小康讨论安排")
        val body = render("康明提到小康计划")
        assertEquals(listOf(place), pages.outsidePreview(title, body, body.length))
        assertEquals(listOf(project, place), pages.outsidePreview(title, body, body.length - 1))
        assertEquals(listOf(project, place), pages.outsidePreview(title, AnnotatedString(""), 0))
        val unlinked = render("小康",listOf(place))
        assertEquals("小康",unlinked.text)
        assertTrue(unlinked.getLinkAnnotations(0, unlinked.length).isEmpty())
    }
}
