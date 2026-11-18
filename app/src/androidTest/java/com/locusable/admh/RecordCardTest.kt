package com.locusable.admh

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.ItemLocation
import com.locusable.admh.speech.*
import com.locusable.admh.ui.cards.RecordContent
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import org.junit.Rule
import org.junit.Test

class RecordCardTest {
    @get:Rule val compose = createComposeRule()
    @Test fun cardsShowDistinctContentWithoutInlineTodoActions() {
        compose.setContent {
            AdmhTheme {
                Surface {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        listOf(
                            CardRecord("item", File("unused"), "护照放在卧室床头柜第二层抽屉。", 0, category = "item",
                                items = listOf(ItemLocation("护照", "卧室床头柜第二层抽屉"))),
                            CardRecord("todo", File("unused"), "明天下午三点提醒我取快递。", 0, category = "todo",
                                reminderText = "取快递", reminderAt = System.currentTimeMillis() + 86_400_000, reminderState = "scheduled"),
                            CardRecord("note", File("unused"), "让灵感先留下来，之后再慢慢整理。", 0)
                        ).forEach { record ->
                            Card { Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                RecordContent(record)
                            } }
                        }
                    }
                }
            }
        }
        compose.onNodeWithText("护照", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("卧室床头柜第二层抽屉", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("取快递", useUnmergedTree = true).assertIsDisplayed()
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("visualReview") == "true") Thread.sleep(15_000)
        compose.onNodeWithContentDescription("标记待办完成").assertDoesNotExist()
        compose.onNodeWithText("修改提醒").assertDoesNotExist()
        compose.onNodeWithText("让灵感先留下来，之后再慢慢整理。", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }
}
