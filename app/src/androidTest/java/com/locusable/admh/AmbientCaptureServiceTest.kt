package com.locusable.admh

import android.Manifest
import android.app.Application
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.capture.*
import com.locusable.admh.speech.*
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AmbientCaptureServiceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @Test fun foregroundMicrophoneContinuesAfterBackgroundAndScreenOff() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.grantRuntimePermission(app.packageName, Manifest.permission.RECORD_AUDIO)
        if (android.os.Build.VERSION.SDK_INT >= 33) automation.grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val store = SpeechModelStore.get(app)
        @Suppress("UNCHECKED_CAST")
        val model = store.javaClass.getDeclaredField("mutableState").apply { isAccessible = true }.get(store) as MutableStateFlow<ModelState>
        val previous = model.value
        try {
            model.value = ModelState.Ready
            compose.setContent { Text("Background capture test") }
            compose.runOnUiThread { AmbientRecorder.start(compose.activity) }
            compose.waitUntil(5000) { AmbientRecorder.state.value.recording }
            compose.runOnUiThread { compose.activity.moveTaskToBack(true) }
            automation.executeShellCommand("input keyevent KEYCODE_SLEEP").close()
            SystemClock.sleep(35_000)
            assertTrue(AmbientRecorder.state.value.toString(), AmbientRecorder.state.value.recording)
            assertTrue("Live microphone samples must keep arriving", AmbientChunk.pendingBytes(app) > 0)
            runBlocking { AmbientRecorder.stop(app) }
            assertFalse(AmbientRecorder.state.value.recording)
            assertFalse(AmbientRecorder.state.value.stopping)
        } finally {
            automation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
            runBlocking { AmbientRecorder.stop(app) }
            model.value = previous
        }
    }
}
