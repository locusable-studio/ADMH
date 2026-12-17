package com.locusable.admh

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
                assertEquals(size.name, if (size == WidgetSize.EXPANDED) 2 else 1, title.lineCount)
                assertTrue(size.name, title.layout.getEllipsisCount(title.lineCount - 1) > 0)
                assertTrue(size.name, title.bottom <= list.height)
            }
        }
    }
}
