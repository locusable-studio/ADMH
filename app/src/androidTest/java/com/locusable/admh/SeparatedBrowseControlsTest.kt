package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.admh.ui.library.NoteLibraryScreen
import com.locusable.admh.ui.memory.MemoryTimelineScreen
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.components.AppSingleChoice
import com.locusable.admh.ui.settings.SettingsPage
import com.locusable.admh.ui.theme.AdmhDarkColors
import com.locusable.admh.ui.theme.Typography
import org.junit.Rule
import org.junit.Test

class SeparatedBrowseControlsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowDarkPageKeepsBackAndLongChoicesReachableAtLargeTextSize() {
        compose.setContent {
            var selected by remember { mutableIntStateOf(0) }
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                MaterialTheme(colorScheme = AdmhDarkColors, typography = Typography) {
                    Box(Modifier.width(320.dp)) {
                        SettingsScaffold(onBack = {}) { padding ->
                            SettingsPage("Appearance", padding) {
                                AppSingleChoice(
                                    listOf("Follow system appearance", "Always use light appearance", "Always use dark appearance"),
                                    selected, { selected = it }, Modifier.width(280.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription(appText(R.string.back)).assertIsDisplayed()
        compose.onNodeWithText("Always use dark appearance").assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithText("Follow system appearance").assertIsNotSelected()
    }

    @Test fun searchingKeepsDateControlsAndChangingDateKeepsQuery() {
        compose.setContent {
            MaterialTheme {
                SettingsScaffold { padding -> NoteLibraryScreen(emptyList(), false, padding, {}, {}) }
            }
        }
        compose.onNodeWithContentDescription(appText(R.string.open_search)).performClick()
        val search = compose.onNodeWithContentDescription(appText(R.string.collection_search_day))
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

    @Test fun memoryTabsPreserveDateAndSearchWhenSwitchingViews() {
        compose.setContent { MaterialTheme { MemoryTimelineScreen {} } }
        val overview = compose.onNodeWithText(appText(R.string.memory_view_overview))
        val original = compose.onNodeWithText(appText(R.string.memory_view_original))
        val nextDay = compose.onNodeWithContentDescription(appText(R.string.memory_next_day))

        overview.assertIsSelected()
        nextDay.assertIsNotEnabled()
        compose.onNodeWithContentDescription(appText(R.string.memory_previous_day)).performClick()
        compose.onNodeWithContentDescription(appText(R.string.open_search)).performClick()
        val search = compose.onNodeWithContentDescription(appText(R.string.collection_search_day))
        search.performTextInput("layout-check")
        androidx.test.espresso.Espresso.closeSoftKeyboard()

        original.performClick().assertIsSelected()
        search.assertTextContains("layout-check")
        nextDay.assertIsEnabled()
        overview.performClick().assertIsSelected()
        search.assertTextContains("layout-check")
        nextDay.assertIsEnabled()
    }
}
