package com.locusable.admh

import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.locusable.admh.widget.WidgetRow
import com.locusable.admh.widget.WidgetSize
import com.locusable.admh.widget.journalWidgetLayout
import com.locusable.admh.widget.journalWidgetRow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class WidgetContrastTest {
    @Test fun cachedRowsUseTheHostThemeWhenRecycled() {
        val app = RuntimeEnvironment.getApplication()
        AppLanguage.initialize(app)
        for (night in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (night) "+notnight" else "+night")
            val cached = WidgetSize.entries.associateWith { size ->
                val row = WidgetRow("1","Release","10:30")
                Triple(journalWidgetLayout(app,size),journalWidgetRow(app,size,row),
                    journalWidgetRow(app,size,row.copy(depth=1)))
            }
            RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
            val host = FrameLayout(app)
            for ((size, views) in cached) {
                val (panel, parent, child) = views
                val widget = panel.apply(app,host)
                val surface = (widget.background as GradientDrawable).color!!.defaultColor
                assertEquals(night,ColorUtils.calculateLuminance(surface) < .5)
                fun checkText(text: TextView, color: Int) {
                    assertEquals(size.name,app.getColor(color),text.currentTextColor)
                    assertTrue(size.name,ColorUtils.calculateContrast(text.currentTextColor,surface) >= 4.5)
                }
                checkText(widget.findViewById(R.id.widget_empty),R.color.widget_secondary)
                if (!size.singleRow) {
                    checkText(widget.findViewById(R.id.widget_title),R.color.widget_foreground)
                    checkText(widget.findViewById(R.id.widget_date),R.color.widget_secondary)
                }
                val row = parent.apply(app,host)
                for (isChild in listOf(true,false)) {
                    (if (isChild) child else parent).reapply(app,row)
                    checkText(row.findViewById(R.id.widget_item_title),
                        if (isChild) R.color.widget_secondary else R.color.widget_foreground)
                    checkText(row.findViewById(R.id.widget_item_date),
                        if (isChild) R.color.widget_secondary else R.color.widget_accent)
                }
            }
        }
    }
}
