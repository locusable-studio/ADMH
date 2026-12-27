package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.locusable.admh.ai.AiProvider
import com.locusable.admh.ui.components.AppFieldLabel
import com.locusable.admh.ui.settings.AiProviderField
import com.locusable.admh.ui.settings.LocalModelContent
import com.locusable.admh.ui.settings.LocalModelSurface
import com.locusable.admh.ui.settings.SettingsDestination
import com.locusable.admh.ui.theme.AdmhTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SecondaryControlsStyleTest {
    @get:Rule val ui = createComposeRule()

    @Test @Config(qualifiers = "zh-rCN-w393dp-h852dp")
    fun chineseProviderAndModelControls() = exercise()

    @Test @Config(qualifiers = "en-rUS-w393dp-h852dp-night")
    fun englishProviderAndModelControls() = exercise()

    private fun exercise() {
        val app = RuntimeEnvironment.getApplication()
        AppLanguage.initialize(app)
        val folder = Files.createTempDirectory(app.filesDir.toPath(), "secondary-style").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = folder }
        val provider = mutableStateOf(AiProvider.OPENAI)
        val url = mutableStateOf("")
        val progress = mutableStateOf<Long?>(null)
        val ready = mutableStateOf(false)
        try {
            ui.setContent {
                CompositionLocalProvider(LocalContext provides context) {
                    AdmhTheme {
                        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            AppFieldLabel(appText(R.string.ai_base_url))
                            AiProviderField(provider.value, provider.value.baseUrl.ifEmpty { url.value }, "responses", true,
                                onEdit = { url.value = it }, onSelect = { provider.value = it })
                            Column(Modifier.testTag("model")) {
                                LocalModelSurface {
                                    LocalModelContent(SettingsDestination.SPEECH_MODEL, "Example model", 250_000_000,
                                        ready.value, progress.value, onDownload = {}, onCancel = {})
                                }
                            }
                        }
                    }
                }
            }
            val preset = ui.onNode(hasText("OpenAI") and hasClickAction())
            preset.assertIsDisplayed().assertTextContains(AiProvider.OPENAI.baseUrl)
            preset.performClick()
            ui.onNode(isPopup()).assertIsDisplayed()
            ui.onNode(hasText(appText(R.string.ai_custom_provider)) and hasAnyAncestor(isPopup())).performClick()
            val field = ui.onNode(hasSetTextAction())
            field.performTextInput("https://example.test/v1")
            field.assertTextContains("https://example.test/v1")
            ui.onNodeWithText(appText(R.string.ai_endpoint_path, "/responses")).assertIsDisplayed()
            val model = ui.onNodeWithTag("model")
            val bounds = model.getUnclippedBoundsInRoot()
            field.performTextReplacement("https://example.test/v1/responses")
            ui.onNodeWithText(appText(R.string.ai_endpoint_path, "/responses")).assertIsDisplayed()
            assertEquals(bounds, model.getUnclippedBoundsInRoot())
            ui.runOnIdle { progress.value = 50_000_000 }
            assertEquals(bounds, model.getUnclippedBoundsInRoot())
            ui.runOnIdle { progress.value = null; ready.value = true }
            assertEquals(bounds, model.getUnclippedBoundsInRoot())
        } finally {
            folder.deleteRecursively()
        }
    }
}
