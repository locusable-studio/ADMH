package com.locusable.admh

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.ui.memory.journalDisplay
import com.locusable.admh.ui.memory.outsidePreview
import org.junit.Assert.*
import org.junit.Test

class JournalPageLinksTest {
    private val person = JournalPage("person", "康明", "", aliases = listOf("小康", "Ann"))
    private val project = JournalPage("project", "小康计划", "")
    private val place = JournalPage("place", "杭州", "")
    private val pages = listOf(person, project, place)

    private fun render(text: String, pages: List<JournalPage> = this.pages, go: (String) -> Unit = {}) =
        text.journalDisplay(pages).let { it.linked(AnnotatedString(it.text), TextLinkStyles(), go) }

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
