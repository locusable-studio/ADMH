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
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class CapsuleMotionTest {
    @get:Rule val compose = createComposeRule()
    @Test fun expansionAndCollapseInterpolateBothDimensionsWithFixedRightEdge() {
        var expanded by mutableStateOf(false)
        val record = SavedRecording("test", File("unused"), "短笔记", 0, 3000)
        compose.setContent {
            CuipTheme {
                Box(Modifier.width(360.dp).height(600.dp), contentAlignment = Alignment.BottomEnd) {
                    Surface(Modifier.testTag("capsule")) {
                        CapsuleContentTransition(expanded, 500.dp,
                            summary = { CapsuleSummary(record) },
                            content = { RecordCardContent(record, null, 0, false, {}, {}, {}) })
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
