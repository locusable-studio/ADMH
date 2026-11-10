package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.card.LedgerEntry
import com.locusable.cuip.ui.cards.RecordContent
import com.locusable.cuip.ui.cards.recordContainerColor
import com.locusable.cuip.ui.cards.recordForegroundColor
import java.io.File
import org.junit.Rule
import org.junit.Test

class LedgerCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun cardShowsAmountsDirectionsAndOptionalAssociations() {
        val record = CardRecord("ledger-test", File("unused"), "给小王买书花了30元", 0,
            category = "ledger", colorIndex = 3,
            ledgerEntry = LedgerEntry("30", "expense", people = listOf("小王"), items = listOf("书")))
        compose.setContent {
            MaterialTheme {
                Surface(color = recordContainerColor(record.category, record.colorIndex),
                    contentColor = recordForegroundColor(record.category, record.colorIndex)) {
                    Box(Modifier.fillMaxWidth().padding(20.dp)) { RecordContent(record) }
                }
            }
        }
        for (text in listOf("账本", "支出", "−¥30.00", "小王", "书")) {
            compose.onNodeWithText(text).assertIsDisplayed()
        }
        compose.onAllNodesWithText("−¥30.00").assertCountEquals(1)
        compose.onNodeWithText("收入").assertDoesNotExist()
        compose.onAllNodesWithContentDescription("关联人").assertCountEquals(1)
        compose.onAllNodesWithContentDescription("关联物品").assertCountEquals(1)
    }
}
