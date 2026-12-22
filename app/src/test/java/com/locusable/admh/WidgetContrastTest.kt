package com.locusable.admh

import android.app.Application
import android.graphics.drawable.GradientDrawable
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.locusable.admh.ui.theme.AdmhDarkColors
import com.locusable.admh.ui.theme.AdmhLightColors
import com.locusable.admh.ui.theme.ThemeMode
import com.locusable.admh.widget.WidgetRow
import com.locusable.admh.widget.WidgetSize
import com.locusable.admh.widget.WidgetTheme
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
    @Test fun reapplyingAppearanceChangesThePanelIconAndRecycledRowsTogether() {
        val app = RuntimeEnvironment.getApplication()
        AppLanguage.initialize(app)
        val entry = WidgetRow("1", "Review", "10:30")
        for (night in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
            val host = FrameLayout(app)
            for (size in WidgetSize.entries) {
                val widget = journalWidgetLayout(app, size).apply(app, host)
                val row = journalWidgetRow(app, size, entry).apply(app, host)
                for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM)) {
                    val dark = if (mode == ThemeMode.SYSTEM) night else mode == ThemeMode.DARK
                    val base = if (dark) AdmhDarkColors else AdmhLightColors
                    for (dynamic in listOf(true, false)) {
                        val palette = if (!dynamic) base else if (dark) dynamicDarkColorScheme(app) else dynamicLightColorScheme(app)
                        val theme = WidgetTheme(mode, dynamic)
                        journalWidgetLayout(app, size, theme).reapply(app, widget)
                        val surface = (widget.background as GradientDrawable).color!!.defaultColor
                        assertEquals((if (dark) base.surfaceContainerLow else base.surface).toArgb(), surface)
                        val icon = widget.findViewById<ImageView>(R.id.widget_icon)
                        assertEquals(palette.primary.toArgb(), icon.imageTintList!!.defaultColor)
                        assertEquals(palette.primaryContainer.toArgb(), icon.backgroundTintList!!.defaultColor)
                        assertEquals(base.onSurfaceVariant.toArgb(), widget.findViewById<TextView>(R.id.widget_empty).currentTextColor)
                        if (!size.singleRow) {
                            assertEquals(base.onSurface.toArgb(), widget.findViewById<TextView>(R.id.widget_title).currentTextColor)
                            assertEquals(base.onSurfaceVariant.toArgb(), widget.findViewById<TextView>(R.id.widget_date).currentTextColor)
                        }
                        for (depth in listOf(1, 0)) {
                            journalWidgetRow(app, size, entry.copy(depth = depth), theme).reapply(app, row)
                            assertEquals((if (depth == 0) base.onSurface else base.onSurfaceVariant).toArgb(),
                                row.findViewById<TextView>(R.id.widget_item_title).currentTextColor)
                            assertEquals((if (depth == 0) palette.primary else base.onSurfaceVariant).toArgb(),
                                row.findViewById<TextView>(R.id.widget_item_date).currentTextColor)
                        }
                    }
                }
            }
        }
    }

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
