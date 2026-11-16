package com.locusable.cuip

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.card.LedgerEntry
import com.locusable.cuip.ui.AppContent
import com.locusable.cuip.ui.theme.CuipTheme
import com.locusable.cuip.ui.theme.ThemePreference
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun appOpensActiveNotesAndArchiveIsSeparate() {
        compose.setContent { CuipTheme {
            AppContent(true, listOf(CardRecord("active", File("unused"), "未归档内容", 1),
                CardRecord("archived", File("unused"), "归档内容", 2, archived = true)), {}, {})
        } }
        compose.onNodeWithText("未归档内容").assertIsDisplayed()
        compose.onNodeWithText("归档内容").assertDoesNotExist()
        compose.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.Tab)).assertCountEquals(0)
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.externalCacheDir, "note-library.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        compose.onNodeWithContentDescription(appText(R.string.settings)).performClick()
        compose.onNodeWithText(com.locusable.cuip.ui.settings.settingLabel("关于")).assertExists()
        compose.onNodeWithText(com.locusable.cuip.ui.settings.settingLabel("记录")).performClick()
        compose.onNodeWithText(appText(R.string.archive_records)).performClick()
        compose.onNodeWithText("归档内容").assertIsDisplayed()
        compose.onNodeWithText("未归档内容").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        compose.onNodeWithText(appText(R.string.export_all)).assertExists()
    }

    @Test fun searchIncludesTitlesTagsAndStructuredFields() {
        compose.setContent { CuipTheme {
            AppContent(true, listOf(CardRecord("active", File("unused"), "正文", 1, title = "装修", tags = listOf("厨房")),
                CardRecord("ledger", File("unused"), "午餐支出", 3, category = "ledger",
                    ledgerEntry = LedgerEntry("35", "expense", items = listOf("咖啡")))), {}, {})
        } }
        val search = compose.onNodeWithContentDescription(appText(R.string.search_notes))
        search.performTextInput("厨房")
        compose.onNodeWithText("正文").assertIsDisplayed()
        compose.onNodeWithText("午餐支出").assertDoesNotExist()
        search.performTextReplacement("咖啡")
        compose.onNodeWithText("午餐支出").assertIsDisplayed()
        compose.onNodeWithText("正文").assertDoesNotExist()
    }

    @Test fun notificationTargetOpensArchivedNoteAndReturnsToActiveLibrary() {
        val target = mutableStateOf<String?>("archived")
        compose.setContent { CuipTheme {
            AppContent(true, listOf(CardRecord("active", File("unused"), "活跃笔记", 1),
                CardRecord("archived", File("unused"), "归档目标", 2, archived = true)), {}, {},
                targetRecordId = target.value, onTargetHandled = { target.value = null })
        } }
        compose.onNodeWithText("归档目标").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.search_notes)).assertDoesNotExist()
        compose.runOnIdle { assertNull(target.value) }
        compose.onNodeWithContentDescription(appText(R.string.back)).performClick()
        compose.onNodeWithText("活跃笔记").assertIsDisplayed()
    }

    @Test fun typeFilteringAndArchivingBelongToTheAppLibrary() {
        val records = mutableStateOf(listOf(CardRecord("note", File("unused"), "待归档笔记", 1),
            CardRecord("item", File("unused"), "物品原文", 2, category = "item",
                items = listOf(com.locusable.cuip.domain.card.ItemLocation("钥匙", "玄关")))))
        compose.setContent { CuipTheme {
            AppContent(true, records.value, { target -> records.value = records.value.map {
                if (it.id == target.id) it.copy(archived = true) else it
            } }, {})
        } }
        compose.onNodeWithContentDescription(appText(R.string.filter_cards)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.filter_card_type, appText(R.string.note))).performClick()
        compose.onNodeWithText("待归档笔记").assertIsDisplayed()
        compose.onNodeWithText("物品原文").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.archive)).performClick()
        compose.onNodeWithText("待归档笔记").assertDoesNotExist()
        compose.runOnIdle { assertTrue(records.value.first().archived) }
        compose.onNodeWithContentDescription(appText(R.string.all_card_types)).performClick()
        compose.onNodeWithText("钥匙").assertIsDisplayed()
    }

    @Test fun dynamicColorRowIsLabeledAndTogglesFromItsTitle() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val previous = ThemePreference.state(context).value
        try {
            ThemePreference.setDynamic(context, false)
            compose.setContent { CuipTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
            compose.onNodeWithText(com.locusable.cuip.ui.settings.settingLabel("外观")).performClick()
            compose.onNodeWithText(appText(R.string.dynamic_colors)).assertIsOff().performClick().assertIsOn()
        } finally { ThemePreference.setDynamic(context, previous) }
    }
}
