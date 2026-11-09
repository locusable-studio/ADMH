package com.locusable.cuip

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.ui.theme.CuipLightColors
import com.locusable.cuip.ui.theme.CuipDarkColors
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Rule
import org.junit.Test

class AiSetupLayoutTest {
    @get:Rule val compose = createComposeRule()
    private var original: Map<AiProfile, AiConfig> = emptyMap()

    private fun config(verified: Boolean) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        original = AiProfile.entries.associateWith { AiSettings.load(context, it) }
        AiProfile.entries.forEach { profile ->
            AiSettings.persist(context, if (verified) AiConfig(profile.defaultUrl, "test-placeholder", "test-model", true)
                else AiConfig(profile.defaultUrl, "", ""), profile).await()
        }
    }

    @After fun restoreConfiguration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        original.forEach { (profile, config) -> AiSettings.persist(context, config, profile).await() }
    }

    @Test fun smallScreenLargeTextAndDarkThemeRemainScrollable() {
        config(false)
        var dark by mutableStateOf(false)
        var finished = false
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.8f)) {
                MaterialTheme(colorScheme = if (dark) CuipDarkColors else CuipLightColors) {
                    Box(Modifier.width(320.dp).height(480.dp)) { AiSetupScreen { finished = true } }
                }
            }
        }
        compose.onNodeWithText("模型设置").assertIsDisplayed()
        compose.onNodeWithText("API 密钥").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("验证连接").performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { dark = true }
        compose.onNodeWithText("服务地址").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("跳过").performClick()
        compose.runOnIdle { assertTrue(finished) }
    }

    @Test fun verifiedModelsAdvanceAndReturnWithoutDuplicateActions() {
        config(true)
        var finished = false
        compose.setContent { MaterialTheme { AiSetupScreen { finished = true } } }
        compose.waitUntil(5000) { compose.onAllNodesWithText("下一步").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("验证连接").assertDoesNotExist()
        compose.onNodeWithText("下一步").performScrollTo().performClick()
        compose.onNodeWithText("决策模型").assertIsDisplayed()
        compose.waitUntil(5000) { compose.onAllNodesWithText("完成设置").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("上一步").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText("通用模型").assertIsDisplayed()
        compose.onNodeWithText("下一步").performScrollTo().performClick()
        compose.onNodeWithText("完成设置").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(finished) }
    }

    @Test fun keyboardKeepsFocusedFieldReachable() {
        config(false)
        compose.setContent { MaterialTheme { AiSetupScreen {} } }
        compose.waitUntil(5000) { compose.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().size == 3 }
        compose.onNodeWithText("API 密钥").performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText("API 密钥")).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText("验证连接").performScrollTo().assertIsDisplayed()
    }
}
