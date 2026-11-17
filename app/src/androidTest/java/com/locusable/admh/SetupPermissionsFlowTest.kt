package com.locusable.admh

import android.Manifest
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ui.settings.AiSetupScreen
import org.junit.Rule
import org.junit.Test

class SetupPermissionsFlowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun permissionsAreFinalStepAndBackReturnsToGeneralModel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.grantRuntimePermission(
            instrumentation.targetContext.packageName, Manifest.permission.RECORD_AUDIO)
        var finished = false
        compose.setContent { MaterialTheme { AiSetupScreen(initialStep = 4) { finished = true } } }
        compose.onNodeWithText(appText(R.string.setup_step, 5, 5)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.microphone)).assertIsDisplayed()
        compose.onAllNodesWithText(appText(R.string.permission_required)).assertCountEquals(2)
        compose.onNodeWithText(appText(R.string.battery_saver_permission)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.finish_setup)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.next)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.memory_capture_label)).assertDoesNotExist()
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithText(appText(R.string.setup_step, 4, 5)).assertIsDisplayed()
        compose.runOnIdle { org.junit.Assert.assertFalse(finished) }
    }
}
