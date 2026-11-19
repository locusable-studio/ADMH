package com.locusable.admh

import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.LedgerEntry
import com.locusable.admh.ui.AppContent
import com.locusable.admh.ui.theme.AdmhTheme
import com.locusable.admh.ui.theme.ThemePreference
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class LibraryLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun oldCardsRemainVisibleAndRemovedActionsAreAbsent() {
        compose.setContent { AdmhTheme {
            AppContent(true, listOf(CardRecord("active", File("unused"), "未归档内容", 1),
                CardRecord("archived", File("unused"), "归档内容", 2, archived = true)), {}, {})
        } }
        compose.onNodeWithText("未归档内容").assertIsDisplayed()
        compose.onNodeWithText("归档内容").assertIsDisplayed()
        compose.onAllNodes(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.Tab)).assertCountEquals(0)
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.externalCacheDir, "note-library.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        compose.onNodeWithContentDescription(appText(R.string.settings)).performClick()
        compose.onNodeWithText(com.locusable.admh.ui.settings.settingLabel("关于")).assertExists()
        compose.onNodeWithText(com.locusable.admh.ui.settings.settingLabel("记录")).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.archive_records)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.export_all)).assertDoesNotExist()
    }

    @Test fun searchIncludesTitlesTagsAndStructuredFields() {
        compose.setContent { AdmhTheme {
            AppContent(true, listOf(CardRecord("active", File("unused"), "正文", 1, title = "装修", tags = listOf("厨房")),
                CardRecord("ledger", File("unused"), "午餐支出", 3, category = "ledger",
                    ledgerEntry = LedgerEntry("35", "expense", items = listOf("咖啡")))), {}, {})
        } }
        compose.onNodeWithContentDescription(appText(R.string.open_search)).performClick()
        val search = compose.onNodeWithContentDescription(appText(R.string.collection_search_day))
        search.performTextInput("厨房")
        compose.onNodeWithText("正文").assertIsDisplayed()
        compose.onNodeWithText("午餐支出").assertDoesNotExist()
        search.performTextReplacement("咖啡")
        compose.onNodeWithText("午餐支出").assertIsDisplayed()
        compose.onNodeWithText("正文").assertDoesNotExist()
    }

    @Test fun typeFilteringHasNoArchiveAction() {
        val records = mutableStateOf(listOf(CardRecord("note", File("unused"), "待归档笔记", 1),
            CardRecord("item", File("unused"), "物品原文", 2, category = "item",
                items = listOf(com.locusable.admh.domain.card.ItemLocation("钥匙", "玄关")))))
        compose.setContent { AdmhTheme {
            AppContent(true, records.value, { target -> records.value = records.value.map {
                if (it.id == target.id) it.copy(archived = true) else it
            } }, {})
        } }
        compose.onNodeWithContentDescription(appText(R.string.filter_cards)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.filter_card_type, appText(R.string.note))).performClick()
        compose.onNodeWithText("待归档笔记").assertIsDisplayed()
        compose.onNodeWithText("物品原文").assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.archive)).assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.all_card_types)).performClick()
        compose.onNodeWithText("钥匙").assertIsDisplayed()
    }

    @Test fun reminderOpensTheTargetOnItsOriginalDateAfterRecordsLoad() {
        val records = mutableStateOf(emptyList<CardRecord>())
        val restoration = androidx.compose.ui.test.junit4.StateRestorationTester(compose)
        restoration.setContent { AdmhTheme {
            AppContent(true, records.value, {}, {}, initialNoteId = "reminder-target")
        } }

        compose.runOnIdle {
            val precedingCards = (0 until 15).map { index ->
                CardRecord("preceding-$index", File("unused"), "同一天的其他笔记 $index", index.toLong())
            }
            records.value = precedingCards + CardRecord(
                "reminder-target", File("unused"), "提醒对应的原始笔记", 0,
            )
        }
        compose.onNodeWithTag("note-reminder-target").assertIsDisplayed()
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithTag("note-reminder-target").assertIsDisplayed()
    }

    @Test fun dynamicColorRowIsLabeledAndTogglesFromItsTitle() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val previous = ThemePreference.state(context).value
        try {
            ThemePreference.setDynamic(context, false)
            compose.setContent { AdmhTheme { AppContent(true, emptyList(), {}, {}, initialSettings = true) } }
            compose.onNodeWithText(com.locusable.admh.ui.settings.settingLabel("外观")).performClick()
            compose.onNodeWithText(appText(R.string.dynamic_colors)).assertIsOff().performClick().assertIsOn()
        } finally { ThemePreference.setDynamic(context, previous) }
    }
}
