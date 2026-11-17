package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.admh.ui.library.NoteLibraryScreen
import com.locusable.admh.ui.settings.SettingsScaffold
import java.time.LocalDate
import org.junit.Rule
import org.junit.Test

class SeparatedBrowseControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun searchingKeepsDateControlsAndChangingDateKeepsQuery() {
        compose.setContent {
            MaterialTheme {
                SettingsScaffold { padding -> NoteLibraryScreen(emptyList(), false, padding, {}, {}) }
            }
        }
        val search = compose.onNodeWithContentDescription(appText(R.string.collection_search))
        search.performTextInput("layout-check")
        compose.onNodeWithContentDescription(appText(R.string.memory_previous_day)).assertIsDisplayed().performClick()
        search.assertTextContains("layout-check")
        compose.onNodeWithContentDescription(appText(R.string.memory_calendar_open)).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(appText(R.string.memory_previous_month)).assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithContentDescription(appText(R.string.clear_search)).performClick()
        search.assertTextContains("")
        compose.onNodeWithContentDescription(appText(R.string.memory_next_day)).assertIsEnabled()
    }
}
