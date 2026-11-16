package com.locusable.admh

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.data.migration.MigrationProgress
import com.locusable.admh.ui.settings.MigrationBannerContent
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DataMigrationUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun progressWaitingRetryAndCompletionRemainUsable() {
        var progress by mutableStateOf(MigrationProgress("running", 12, 30))
        var opened = false
        var retried = false
        var dark by mutableStateOf(false)
        compose.setContent {
            MaterialTheme(colorScheme = if (dark) com.locusable.admh.ui.theme.CuipDarkColors else com.locusable.admh.ui.theme.CuipLightColors,
                typography = com.locusable.admh.ui.theme.Typography) {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, if (dark) 1.3f else 1f)) {
                Column(Modifier.width(360.dp)) {
                    MigrationBannerContent(progress, { opened = true }, { retried = true })
                }
                }
            }
        }
        compose.onNodeWithText(appText(R.string.migration_running)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.migration_count, 12, 30)).assertIsDisplayed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val screenshot = compose.onNodeWithTag("data-migration").captureToImage().asAndroidBitmap()
        java.io.File(context.externalCacheDir, "migration-running.png").outputStream().use {
            screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.runOnIdle { progress = progress.copy(phase = "waiting_model") }
        compose.onNodeWithText(appText(R.string.migration_open_models)).assertIsDisplayed().performClick()
        compose.runOnIdle { dark = true }
        compose.onNodeWithText(appText(R.string.migration_open_models)).assertIsDisplayed()
        java.io.File(context.externalCacheDir, "migration-dark.png").outputStream().use {
            compose.onNodeWithTag("data-migration").captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        compose.runOnIdle { assertTrue(opened); progress = progress.copy(phase = "failed") }
        compose.onNodeWithText(appText(R.string.migration_retry)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(retried); progress = MigrationProgress() }
        compose.onNodeWithTag("data-migration").assertDoesNotExist()
    }
}
