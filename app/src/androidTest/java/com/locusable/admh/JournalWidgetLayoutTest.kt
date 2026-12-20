package com.locusable.admh

import android.text.Spanned
import android.text.style.BulletSpan
import android.text.style.LeadingMarginSpan
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.widget.WidgetRow
import com.locusable.admh.widget.WidgetSize
import com.locusable.admh.widget.journalWidgetLayout
import com.locusable.admh.widget.journalWidgetRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class JournalWidgetLayoutTest {
    @Test fun recyclingRowsKeepsTheTimeAlignedAndRestoresTheParentStyle() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val density = context.resources.displayMetrics.density
        val event = WidgetRow("event", "产品评审会", "10:30")
        val topic = WidgetRow("topic", "确认上线时间".repeat(20), "10:38", depth = 1)
        instrumentation.runOnMainSync {
            val host = FrameLayout(context)
            for (size in WidgetSize.entries) {
                val row = journalWidgetRow(context, size, event).apply(context, host)
                val title = row.findViewById<TextView>(R.id.widget_item_title)
                val time = row.findViewById<TextView>(R.id.widget_item_date)
                val parentSize = title.textSize
                val height = row.minimumHeight
                val width = size.width - if (size.singleRow) 58 else 16
                for (depth in 1..2) {
                    journalWidgetRow(context, size, topic.copy(depth = depth)).reapply(context, row)
                    row.measure(View.MeasureSpec.makeMeasureSpec((width * density).roundToInt(), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                    row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                    val text = title.text as Spanned
                    val margins = text.getSpans(0, text.length, LeadingMarginSpan::class.java)
                    val indent = if (size == WidgetSize.COMPACT) 4 + depth * 4 else 14 * depth
                    assertEquals(size.name, 1, margins.count { it is BulletSpan })
                    for (first in listOf(true, false)) {
                        assertEquals(size.name, (indent * density).roundToInt(), margins.sumOf { it.getLeadingMargin(first) })
                    }
                    assertTrue(size.name, title.textSize < parentSize)
                    val themed = android.os.Build.VERSION.SDK_INT >= 31
                    assertEquals(size.name, context.getColor(if (themed) R.color.widget_secondary else R.color.widget_foreground), title.currentTextColor)
                    assertEquals(size.name, context.getColor(if (themed) R.color.widget_secondary else R.color.widget_accent), time.currentTextColor)
                    assertTrue(size.name, title.layout.getEllipsisStart(0) > 0 || title.lineCount > 1)
                    if (size.inlineTime) {
                        assertEquals(size.name, title.top + title.baseline, time.top + time.baseline)
                    }
                }
                journalWidgetRow(context, size, event.copy(gapBefore = true)).reapply(context, row)
                assertEquals(size.name, !size.singleRow, row.minimumHeight > height)
                assertEquals(size.name, event.title, title.text.toString())
                val restored = title.text as? Spanned
                assertTrue(size.name, restored?.getSpans(0, restored.length, LeadingMarginSpan::class.java).isNullOrEmpty())
                assertEquals(size.name, parentSize, title.textSize, 0f)
                assertEquals(size.name, context.getColor(R.color.widget_foreground), title.currentTextColor)
                assertEquals(size.name, context.getColor(R.color.widget_accent), time.currentTextColor)
                journalWidgetRow(context, size, event).reapply(context, row)
                assertEquals(size.name, height, row.minimumHeight)
            }
        }
    }

    @Test fun everySizeFitsARecordAndKeepsTheTitleVisible() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val density = context.resources.displayMetrics.density
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).roundToInt(), View.MeasureSpec.EXACTLY)
        instrumentation.runOnMainSync {
            val host = FrameLayout(context)
            val entry = WidgetRow("entry", "周末出游安排".repeat(20), "17:42")
            for (size in WidgetSize.entries) {
                val panel = journalWidgetLayout(context, size).apply(context, host)
                val empty = panel.findViewById<TextView>(R.id.widget_empty)
                assertTrue(empty.text.isNotBlank())
                empty.visibility = View.GONE
                val list = panel.findViewById<View>(R.id.widget_list)
                list.visibility = View.VISIBLE
                panel.measure(exact(size.width), exact(size.height))
                panel.layout(0, 0, panel.measuredWidth, panel.measuredHeight)
                assertTrue(size.name, list.height >= 47 * density)
                val row = journalWidgetRow(context, size, entry).apply(context, host)
                row.measure(View.MeasureSpec.makeMeasureSpec(list.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)
                val title = row.findViewById<TextView>(R.id.widget_item_title)
                val time = row.findViewById<TextView>(R.id.widget_item_date)
                assertTrue(size.name, title.width > 0 && title.height > 0)
                assertEquals(size.name, size != WidgetSize.COMPACT, time.visibility == View.VISIBLE)
                if (size.inlineTime) {
                    assertEquals(size.name, title.top + title.baseline, time.top + time.baseline)
                }
                assertEquals(size.name, if (size == WidgetSize.EXPANDED) 2 else 1, title.lineCount)
                assertTrue(size.name, title.layout.getEllipsisCount(title.lineCount - 1) > 0)
                val bounds = android.graphics.Rect()
                title.getDrawingRect(bounds)
                (row as android.view.ViewGroup).offsetDescendantRectToMyCoords(title, bounds)
                assertTrue(size.name, bounds.bottom <= list.height)
            }
        }
    }
}
