package com.locusable.cuip

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Rule
import org.junit.Test
import java.io.File

class LocationSheetTest {
    @get:Rule val compose = createComposeRule()
    @Test fun locationIncludesOtherRecordsOutsideSearchAndDeduplicates() {
        val records = listOf(
            SavedRecording("a", File("unused"), "钥匙在抽屉", 1, category = "item",
                items = listOf(ItemLocation("钥匙", "抽屉"))),
            SavedRecording("b", File("unused"), "护照在抽屉", 2, category = "item",
                items = listOf(ItemLocation("护照", "抽屉"), ItemLocation("钥匙", "抽屉"))),
            SavedRecording("c", File("unused"), "充电器在桌面", 3, category = "item",
                items = listOf(ItemLocation("充电器", "桌面")))
        )
        compose.setContent {
            CuipTheme { LibraryScreen(true, records, null, 0, false, {}, {}, {}, {}) }
        }
        compose.onNodeWithContentDescription("搜索记录").performTextInput("钥匙在抽屉")
        compose.onNodeWithText("抽屉", useUnmergedTree = true).performClick()
        compose.onNodeWithText("2 件物品").assertIsDisplayed()
        compose.onNodeWithText("护照").assertIsDisplayed()
        compose.onNodeWithText("充电器").assertDoesNotExist()
    }
}
