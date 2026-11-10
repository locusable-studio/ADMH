package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.locusable.cuip.ui.settings.SettingsPageTitle
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SettingsHeaderTest {
    @get:Rule val compose = createComposeRule()

    private fun checkHeaders(scale: Float) {
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                CuipTheme {
                    Column(Modifier.width(520.dp)) {
                        Box(Modifier.testTag("home")) { SettingsPageTitle("Cuip Assistant") }
                        Box(Modifier.testTag("child")) { SettingsPageTitle("模型设置", {}) }
                        Box(Modifier.testTag("about")) { SettingsPageTitle("关于") }
                    }
                }
            }
        }
        val home = compose.onNodeWithTag("home").fetchSemanticsNode().boundsInRoot
        for (tag in listOf("child", "about")) {
            assertEquals(home.height, compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot.height, 0.5f)
        }
    }

    @Test fun chineseAndEnglishHeadersHaveEqualHeight() = checkHeaders(1f)
    @Test fun enlargedTextKeepsEqualHeaderHeight() = checkHeaders(1.3f)
}
