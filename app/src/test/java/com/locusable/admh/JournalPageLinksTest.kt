package com.locusable.admh

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import com.locusable.admh.data.memory.JournalPage
import com.locusable.admh.ui.memory.displayJournalText
import com.locusable.admh.ui.memory.outsidePreview
import com.locusable.admh.ui.memory.withPageLinks
import org.junit.Assert.*
import org.junit.Test

class JournalPageLinksTest {
    private val person = JournalPage("person", "康明", "", aliases = listOf("小康", "Ann"))
    private val project = JournalPage("project", "小康计划", "")
    private val place = JournalPage("place", "杭州", "")
    private val pages = listOf(person, project, place)

    @Test fun oldNamesKeepTheirSpellingAndOpenTheSamePageAsTheNewName() {
        val routes = mutableListOf<String>()
        val text = AnnotatedString("[[小康]]提到小康计划，康明和ANN，JoAnn".displayJournalText())
            .withPageLinks(pages, TextLinkStyles()) { routes.add(it) }
        assertEquals("小康提到小康计划，康明和ANN，JoAnn", text.text)
        val links = text.getLinkAnnotations(0, text.length)
        assertEquals(listOf("小康", "小康计划", "康明", "ANN"), links.map { text.text.substring(it.start, it.end) })
        for (range in links) {
            val link = range.item as LinkAnnotation.Clickable
            link.linkInteractionListener!!.onClick(link)
        }
        assertEquals(listOf("page/person", "page/project", "page/person", "page/person"), routes)
    }

    @Test fun onlyLinkedPagesWithoutAFullyVisibleMentionNeedAnExtraTarget() {
        val title = AnnotatedString("小康讨论安排").withPageLinks(pages, TextLinkStyles()) {}
        val body = AnnotatedString("康明提到小康计划").withPageLinks(pages, TextLinkStyles()) {}
        assertEquals(listOf(place), pages.outsidePreview(title, body, body.length))
        assertEquals(listOf(project, place), pages.outsidePreview(title, body, body.length - 1))
        assertEquals(listOf(project, place), pages.outsidePreview(title, AnnotatedString(""), 0))
        val unlinked = AnnotatedString("小康").withPageLinks(listOf(place), TextLinkStyles()) {}
        assertTrue(unlinked.getLinkAnnotations(0, unlinked.length).isEmpty())
    }
}
