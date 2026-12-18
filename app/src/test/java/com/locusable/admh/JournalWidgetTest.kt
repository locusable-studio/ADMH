package com.locusable.admh

import com.locusable.admh.data.memory.JournalHeading
import com.locusable.admh.widget.WidgetSize
import com.locusable.admh.widget.journalWidgetRows
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Test

class JournalWidgetTest {
    private fun entry(id: String, minute: Int, parent: String? = null, title: String = id) =
        JournalHeading(id, minute * 60_000L, title, parent)

    @Test fun newestEventsComeFirstAndTheirTopicsStayInMeetingOrder() {
        val rows = journalWidgetRows(listOf(
            entry("morning", 555, "yesterday"),
            entry("meeting", 630),
            entry("first", 632, "meeting", "联系[[小康]]"),
            entry("second", 635, "meeting"),
            entry("third", 635, "meeting"),
            entry("lunch", 680),
            entry("afternoon", 720),
        ), ZoneOffset.UTC)
        assertEquals(listOf("afternoon", "lunch", "meeting", "first", "second", "third", "morning"),
            rows.map { it.id })
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 0), rows.map { it.depth })
        assertEquals(listOf("meeting", "morning"), rows.filter { it.gapBefore }.map { it.id })
        assertEquals("10:32", rows[3].time)
        assertEquals("联系小康", rows[3].title)
    }

    @Test fun aLongMeetingKeepsItsParentAndEveryTopic() {
        val meeting = entry("meeting", 600)
        val topics = (1..30).map { entry("topic-$it", 600 + it, meeting.id) }
        val rows = journalWidgetRows(listOf(meeting) + topics + entry("latest", 640), ZoneOffset.UTC)
        assertEquals(listOf("latest", "meeting") + topics.map { it.id }, rows.map { it.id })
        assertEquals(List(30) { 1 }, rows.drop(2).map { it.depth })
    }

    @Test fun deepTopicsKeepTheirOwnTargetsAndStopIndentingAfterTwoLevels() {
        val rows = journalWidgetRows(listOf(
            entry("meeting", 600),
            entry("topic", 601, "meeting"),
            entry("decision", 602, "topic"),
            entry("detail", 603, "decision"),
            entry("next", 604, "meeting"),
        ), ZoneOffset.UTC)
        assertEquals(listOf("meeting", "topic", "decision", "detail", "next"), rows.map { it.id })
        assertEquals(listOf(0, 1, 2, 2, 1), rows.map { it.depth })
        assertEquals(emptyList<String>(), rows.filter { it.gapBefore }.map { it.id })
    }

    @Test fun resizingKeepsTheHeaderOutOfSingleRowWidgets() {
        assertEquals(WidgetSize.COMPACT, WidgetSize.forBounds(110, 54))
        assertEquals(WidgetSize.STRIP, WidgetSize.forBounds(340, 64))
        assertEquals(WidgetSize.SLIM, WidgetSize.forBounds(110, 180))
        assertEquals(WidgetSize.NARROW, WidgetSize.forBounds(165, 148))
        assertEquals(WidgetSize.STANDARD, WidgetSize.forBounds(330, 148))
        assertEquals(WidgetSize.EXPANDED, WidgetSize.forBounds(330, 220))
    }

    @Test fun legacyBoundsFollowTheSameBreakpointsAsResponsiveLayouts() {
        for (width in listOf(110, 145, 154, 175, 227, 228, 350, 600)) {
            for (height in listOf(54, 90, 107, 108, 149, 179, 180, 260)) {
                val closest = WidgetSize.entries.filter { it.width <= width && it.height <= height }
                    .minBy { (width - it.width).squared() + (height - it.height).squared() }
                assertEquals("$width x $height", closest, WidgetSize.forBounds(width, height))
            }
        }
    }

    private fun Int.squared() = this * this
}
