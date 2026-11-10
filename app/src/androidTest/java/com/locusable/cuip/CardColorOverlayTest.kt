package com.locusable.cuip

import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.cards.RecordCardContent
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class CardColorOverlayTest {
    @get:Rule val compose = createComposeRule()

    @Test fun colorStripOverlaysHeaderAndClosesAfterSelectionWithoutResizingCard() {
        var color by mutableIntStateOf(6)
        compose.setContent {
            CuipTheme {
                Surface(Modifier.width(300.dp).testTag("card")) {
                    RecordCardContent(CardRecord("color-test", File("unused"), "测试正文", 0, colorIndex = color),
                        null, 0, false, {}, {}, showColors = true, onSetColor = { _, selected -> color = selected; true })
                }
            }
        }
        val initial = compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithContentDescription(appText(R.string.color_0)).assertDoesNotExist()
        compose.onNodeWithTag("record-color-toggle").performClick()
        compose.waitForIdle()
        assertEquals(initial, compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription(appText(R.string.color_11)).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(12, color)
        compose.onNodeWithContentDescription(appText(R.string.color_11)).assertDoesNotExist()
        assertEquals(initial, compose.onNodeWithTag("card").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithText("测试正文").assertIsDisplayed()
    }
}
