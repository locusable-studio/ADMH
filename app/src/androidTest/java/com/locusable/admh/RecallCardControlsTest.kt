package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.library.NoteLibraryScreen
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.theme.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class RecallCardControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun recallUsesSearchWithoutTypeOrColorControls() {
        val now = System.currentTimeMillis()
        compose.setContent {
            MaterialTheme(colorScheme = AdmhLightColors, typography = Typography) {
                SettingsScaffold { padding ->
                    NoteLibraryScreen(listOf(
                        CardRecord("note", File("unused"), "笔记正文", now, title = "测试笔记"),
                        CardRecord("todo", File("unused"), "待办正文", now, category = "todo", reminderText = "测试待办"),
                    ), false, padding, {}, {})
                }
            }
        }
        compose.onNodeWithTag("record-color-toggle").assertDoesNotExist()
        compose.onNodeWithText("测试笔记").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.filter_cards)).assertDoesNotExist()
        compose.onNodeWithContentDescription(appText(R.string.open_search)).performClick()
        val search = compose.onNodeWithContentDescription(appText(R.string.collection_search_day))
        search.performTextInput("测试待办")
        compose.onNodeWithText("测试笔记").assertDoesNotExist()
        compose.onNode(hasText("测试待办") and !hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.clear_search)).performClick()
        compose.onNodeWithText("测试笔记").assertIsDisplayed()
    }
}
