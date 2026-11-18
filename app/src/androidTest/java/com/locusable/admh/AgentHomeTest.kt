package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.capture.AmbientRecorder
import com.locusable.admh.capture.CaptureState
import com.locusable.admh.ui.assistant.AgentHomeScreen
import com.locusable.admh.ui.assistant.ConversationViewModel
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.*

class AgentHomeTest {
    @get:Rule val compose = createComposeRule()
    @Test fun homeUsesTextAndSeparatesMemoriesFromCards() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val root = File(app.cacheDir, "agent-home-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val voice = ConversationViewModel(app, context)
        var memoriesOpened = false
        var notesOpened = false
        val previous = AmbientRecorder.state.value
        try {
            AmbientRecorder.mutableState.value = CaptureState(recording = true)
            compose.setContent { AdmhTheme {
                AgentHomeScreen(voice, PaddingValues(16.dp), {}, { notesOpened = true }, { memoriesOpened = true }, {})
            } }
            val bitmap = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            File(app.externalCacheDir, "agent-home-current.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            compose.onNodeWithTag("chat-input").assertIsDisplayed().performTextInput("今天聊了什么？")
            compose.onNodeWithTag("chat-send").assertIsEnabled()
            androidx.test.espresso.Espresso.closeSoftKeyboard()
            compose.onNodeWithContentDescription(appText(R.string.start_recording)).assertDoesNotExist()
            compose.onNodeWithText(appText(R.string.all_day_memory)).performClick()
            compose.onNodeWithText(appText(R.string.note_cards)).performClick()
            compose.runOnIdle { assertTrue(memoriesOpened); assertTrue(notesOpened); assertTrue(AmbientRecorder.state.value.recording) }
        } finally { compose.runOnIdle { AmbientRecorder.mutableState.value = previous }; root.deleteRecursively() }
    }
}
