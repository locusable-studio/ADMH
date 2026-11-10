package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.assistant.CapsuleContentTransition
import com.locusable.cuip.ui.assistant.CapsuleSummary
import com.locusable.cuip.ui.cards.RecordCardContent
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CapsuleMotionTest {
    @get:Rule val compose = createComposeRule()
    @Test fun longExpandedCardScrollsOnlyWithTheList() {
        compose.setContent {
            CuipTheme {
                androidx.compose.foundation.lazy.LazyColumn(
                    Modifier.width(320.dp).height(300.dp).testTag("list"), reverseLayout = true
                ) {
                    item {
                        CapsuleContentTransition(true, summary = {}, content = {
                            repeat(30) { androidx.compose.material3.Text("正文第$it 行", Modifier.height(40.dp)) }
                        })
                    }
                }
            }
        }
        compose.onAllNodes(hasScrollAction()).assertCountEquals(1)
        compose.onNodeWithText("正文第0 行").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("正文第29 行").performScrollTo().assertIsDisplayed()
    }

    @Test fun expansionAndCollapseInterpolateBothDimensionsWithFixedRightEdge() {
        var expanded by mutableStateOf(false)
        val record = CardRecord("test", File("unused"), "短笔记", 0, 3000)
        compose.setContent {
            CuipTheme {
                Box(Modifier.width(360.dp).height(600.dp), contentAlignment = Alignment.BottomEnd) {
                    Surface(Modifier.testTag("capsule")) {
                        CapsuleContentTransition(expanded,
                            summary = { CapsuleSummary(record) },
                            content = { RecordCardContent(record, null, 0, false, {}, {}) })
                    }
                }
            }
        }
        val small = compose.onNodeWithTag("capsule").fetchSemanticsNode().boundsInRoot
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { expanded = true }
        compose.mainClock.advanceTimeBy(96)
        val opening = compose.onNodeWithTag("capsule").fetchSemanticsNode().boundsInRoot
        compose.mainClock.advanceTimeBy(320)
        val large = compose.onNodeWithTag("capsule").fetchSemanticsNode().boundsInRoot
        assertTrue(opening.width > small.width && opening.width < large.width)
        assertTrue(opening.height > small.height && opening.height < large.height)
        assertEquals(small.right, opening.right, 1f)
        assertEquals(small.bottom, opening.bottom, 1f)
        compose.runOnIdle { expanded = false }
        compose.mainClock.advanceTimeBy(96)
        val closing = compose.onNodeWithTag("capsule").fetchSemanticsNode().boundsInRoot
        assertTrue(closing.width > small.width && closing.width < large.width)
        assertTrue(closing.height > small.height && closing.height < large.height)
        assertEquals(small.right, closing.right, 1f)
        compose.mainClock.advanceTimeBy(320)
        val end = compose.onNodeWithTag("capsule").fetchSemanticsNode().boundsInRoot
        assertEquals(small, end)
        compose.mainClock.autoAdvance = true
    }
}
