package com.locusable.admh

import com.locusable.admh.widget.WidgetSize
import org.junit.Assert.assertEquals
import org.junit.Test

class JournalWidgetTest {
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
