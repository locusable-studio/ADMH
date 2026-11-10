package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.ui.assistant.CapsuleSummary
import com.locusable.cuip.ui.theme.CuipTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CapsuleWidthTest {
    @get:Rule val compose = createComposeRule()
    @Test fun shortContentShrinksAndLongContentKeepsRightEdge() {
        compose.setContent {
            CuipTheme {
                Column(Modifier.width(280.dp), horizontalAlignment = Alignment.End) {
                    listOf("短内容", "这是一段用于检查胶囊最大宽度和省略行为的很长的内容").forEachIndexed { i, text ->
                        Surface(Modifier.wrapContentWidth().testTag("pill$i")) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                CapsuleSummary(CardRecord("$i", File("unused"), text, 0))
                            }
                        }
                    }
                }
            }
        }
        val short = compose.onNodeWithTag("pill0").fetchSemanticsNode().boundsInRoot
        val long = compose.onNodeWithTag("pill1").fetchSemanticsNode().boundsInRoot
        assertTrue(short.width < long.width)
        assertEquals(short.right, long.right, 1f)
        assertEquals(short.height, long.height, 1f)
    }
}
