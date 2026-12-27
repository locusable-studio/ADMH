package com.locusable.admh

import android.app.Application
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.core.view.drawToBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.locusable.admh.ui.components.AppChoiceRow
import com.locusable.admh.ui.components.AppSectionTabs
import com.locusable.admh.ui.components.AppScrollableTabs
import com.locusable.admh.ui.memory.TaskCheckbox
import com.locusable.admh.ui.theme.AdmhDarkColors
import com.locusable.admh.ui.theme.AdmhLightColors
import com.locusable.admh.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StyleFeedbackTest {
    @get:Rule val ui = createComposeRule()
    private lateinit var host: View

    private fun verifyPaint(node: SemanticsNodeInteraction, expected: Color, y: (Int) -> Int) {
        val bounds = node.fetchSemanticsNode().boundsInRoot
        val actual = ui.runOnIdle {
            val bitmap = host.drawToBitmap()
            Color(bitmap.getPixel(bounds.center.x.toInt(), bounds.top.toInt() + y(bounds.height.toInt())))
        }
        assertEquals(expected.red, actual.red, .015f)
        assertEquals(expected.green, actual.green, .015f)
        assertEquals(expected.blue, actual.blue, .015f)
    }

    @Test @Config(qualifiers = "zh-rCN-w320dp-h720dp")
    fun chineseLightSelectionStaysStable() = exercise(false, "自动整理与历史记录", "保留已有记录，处理新内容", listOf("日", "周", "月", "年"))

    @Test @Config(qualifiers = "en-rUS-w320dp-h720dp-night")
    fun englishDarkSelectionStaysStable() = exercise(true, "Recording and transcripts", "Keep recorded conversations available", listOf("Day", "Week", "Month", "Year"))

    private fun exercise(dark: Boolean, title: String, description: String, tabs: List<String>) {
        val selected = mutableStateOf(true)
        val tab = mutableStateOf(0)
        val colors = if (dark) AdmhDarkColors else AdmhLightColors
        ui.setContent {
            host = LocalView.current
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.4f)) {
                MaterialTheme(colorScheme = colors, typography = Typography) {
                    Column(Modifier.width(280.dp).background(colors.surface)) {
                        AppChoiceRow(title, selected.value, description = description) { selected.value = !selected.value }
                        AppSectionTabs(tabs, tab.value) { tab.value = it }
                    }
                }
            }
        }
        val row = ui.onNodeWithText(title).assertIsSelected()
        val label = ui.onNodeWithText(title, useUnmergedTree = true)
        val detail = ui.onNodeWithText(description, useUnmergedTree = true)
        val labelBounds = label.getUnclippedBoundsInRoot()
        val detailBounds = detail.getUnclippedBoundsInRoot()
        val layout = row.getUnclippedBoundsInRoot()
        fun verifyPaint(expected: Color) = verifyPaint(row, expected) { it - 4 }
        val rest = colors.primaryContainer.copy(alpha = .66f).compositeOver(colors.surface)
        verifyPaint(rest)
        row.performTouchInput { down(center) }
        try {
            ui.mainClock.advanceTimeBy(100)
            verifyPaint(colors.primary.copy(alpha = .055f).compositeOver(rest))
            assertEquals(layout, row.getUnclippedBoundsInRoot())
        } finally {
            row.performTouchInput { up() }
        }
        row.assertIsNotSelected()
        verifyPaint(colors.surface)
        assertEquals(labelBounds, label.getUnclippedBoundsInRoot())
        assertEquals(detailBounds, detail.getUnclippedBoundsInRoot())

        val last = ui.onNodeWithText(tabs.last()).performScrollTo()
        val lastBounds = last.getUnclippedBoundsInRoot()
        last.performClick().assertIsSelected()
        assertEquals(lastBounds, last.getUnclippedBoundsInRoot())
    }

    @Test @Config(qualifiers = "zh-rCN-w393dp-h852dp")
    fun fixedTabsOnlyTintTheLabelOnPress() = verifyTabs(false, listOf("物品位置", "项目进展", "阅读"))

    @Test @Config(qualifiers = "en-rUS-w393dp-h852dp-night")
    fun scrollingTabsOnlyTintTheLabelOnPress() = verifyTabs(true,
        listOf("Projects", "Reading", "Daily spending", "Weekend plans", "Training", "Ideas"))

    private fun verifyTabs(dark: Boolean, labels: List<String>) {
        val colors = if (dark) AdmhDarkColors else AdmhLightColors
        val index = mutableStateOf(0)
        ui.setContent {
            host = LocalView.current
            MaterialTheme(colorScheme = colors, typography = Typography) {
                Column(Modifier.width(353.dp).background(colors.surface)) {
                    AppScrollableTabs(labels, index.value, labels.map { R.drawable.ic_book_a }) { index.value = it }
                }
            }
        }
        val target = ui.onNodeWithText(labels[1]).assertIsNotSelected()
        val bounds = target.getUnclippedBoundsInRoot()
        fun tint(index: Int): Color {
            val results = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(labels[index], useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            return results.single().layoutInput.style.color
        }
        fun verifyBackground() = verifyPaint(target, colors.surface) { it / 8 }
        assertEquals(colors.onSurfaceVariant, tint(1))
        verifyBackground()
        target.performTouchInput { down(center) }
        try {
            ui.mainClock.advanceTimeBy(300)
            target.assertIsNotSelected()
            assertEquals(colors.primary, tint(0))
            assertEquals(colors.onSurface, tint(1))
            assertEquals(bounds, target.getUnclippedBoundsInRoot())
            verifyBackground()
        } finally {
            target.performTouchInput { up() }
        }
        target.assertIsSelected()
        assertEquals(colors.primary, tint(1))
        ui.onNodeWithText(labels.first()).assertIsNotSelected()
        verifyBackground()
    }

    @Test @Config(qualifiers = "zh-rCN-w393dp-h852dp")
    fun lightCheckboxOnlyPaintsInsideTheControl() = verifyCheckbox(false)

    @Test @Config(qualifiers = "en-rUS-w393dp-h852dp-night")
    fun darkCheckboxOnlyPaintsInsideTheControl() = verifyCheckbox(true)

    private fun verifyCheckbox(dark: Boolean) {
        val done = mutableStateOf(false)
        val colors = if (dark) AdmhDarkColors else AdmhLightColors
        ui.setContent {
            host = LocalView.current
            MaterialTheme(colorScheme = colors, typography = Typography) {
                Column(Modifier.background(colors.surface)) {
                    TaskCheckbox(done.value, "Screening") { done.value = !done.value }
                }
            }
        }
        val box = ui.onNode(isToggleable()).assertIsOff().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        val bounds = box.getUnclippedBoundsInRoot()
        box.performTouchInput { down(center) }
        try {
            ui.mainClock.advanceTimeBy(300)
            box.assertIsOff()
            verifyPaint(box, colors.primary.copy(alpha = .16f).compositeOver(colors.surface)) { it / 2 }
            verifyPaint(box, colors.surface) { it / 4 }
        } finally {
            box.performTouchInput { cancel() }
        }
        ui.mainClock.advanceTimeBy(300)
        box.assertIsOff()
        verifyPaint(box, colors.surface) { it / 2 }
        box.performTouchInput { click() }
        box.assertIsOn()
        assertEquals(bounds, box.getUnclippedBoundsInRoot())
        verifyPaint(box, colors.surface) { it / 4 }
    }
}
