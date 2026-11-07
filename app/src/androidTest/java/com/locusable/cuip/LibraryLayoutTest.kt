package com.locusable.cuip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Rule
import org.junit.Test
import java.io.File

class LibraryLayoutTest {
    @get:Rule val compose = createComposeRule()
    @Test fun largeTextKeepsPlaybackAndDeleteVisible() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                CuipTheme {
                    LibraryScreen(true, listOf(SavedRecording("test", File("unused"), "闪念测试", System.currentTimeMillis(), 15000)),
                        null, 0, false, {}, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText("闪念测试").assertIsDisplayed()
        compose.onNodeWithContentDescription("播放语音").assertIsDisplayed()
        compose.onNodeWithContentDescription("归档记录").assertIsDisplayed().performClick()
        compose.onNodeWithText("归档这条记录？").assertIsDisplayed()
    }
}
