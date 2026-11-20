package com.locusable.admh

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ai.*
import com.locusable.admh.ui.settings.AiSetupScreen
import com.locusable.admh.ui.settings.AiSettingsCard
import com.locusable.admh.ui.theme.AdmhDarkColors
import com.locusable.admh.ui.theme.AdmhLightColors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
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
        compose.setContent {
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, 1.8f)) {
                MaterialTheme(colorScheme = if (dark) AdmhDarkColors else AdmhLightColors) {
                    Column(Modifier.width(320.dp).height(480.dp).verticalScroll(rememberScrollState())) { AiSettingsCard() }
                }
            }
        }
        compose.onNodeWithText(appText(R.string.api_key)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.verify)).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        compose.runOnIdle { dark = true }
        compose.onNodeWithText(appText(R.string.ai_provider)).performScrollTo().performClick()
        compose.onNodeWithText("DeepSeek").assertIsDisplayed().performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("DeepSeek").fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText("DeepSeek").assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.skip)).assertDoesNotExist()
    }

    @Test fun verifiedModelsAdvanceAndReturnWithoutDuplicateActions() {
        config(true)
        var finished = false
        compose.setContent { MaterialTheme { AiSetupScreen { finished = true } } }
        compose.waitUntil(5000) { compose.onAllNodesWithText(appText(R.string.next)).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithText(appText(R.string.verify)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.next)).performScrollTo().performClick()
        compose.onNodeWithText(appText(R.string.finish_setup)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("上一步").assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText(appText(R.string.general_model)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.next)).performScrollTo().performClick()
        compose.onNodeWithText(appText(R.string.finish_setup)).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(appText(R.string.skip)).assertDoesNotExist()
        compose.runOnIdle { assertFalse(finished) }
    }

    @Test fun keyboardKeepsFocusedFieldReachable() {
        config(false)
        compose.setContent { MaterialTheme { Column(Modifier.verticalScroll(rememberScrollState())) { AiSettingsCard() } } }
        compose.waitUntil(5000) { compose.onAllNodes(hasSetTextAction() and isEnabled()).fetchSemanticsNodes().size == 2 }
        compose.onNodeWithText(appText(R.string.api_key)).performScrollTo().performClick()
        compose.onNode(hasSetTextAction() and hasText(appText(R.string.api_key))).assertIsFocused().assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.verify)).performScrollTo().assertIsDisplayed()
    }
}
