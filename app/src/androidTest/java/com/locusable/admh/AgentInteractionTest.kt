package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isDialog
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.ui.settings.DangerZone
import java.nio.file.Files
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AgentInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun journalPermissionsExplainConfirmationScope() {
        compose.setContent {
            AdmhTheme { DangerZone(clearInProgress = false, onClearConversation = { false }) }
        }
        compose.onNodeWithText(appText(R.string.j_unsafe_info)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.j_auto_info)).assertDoesNotExist()
        compose.onNodeWithText(appText(R.string.clear_chat_history)).assertIsDisplayed()
    }

    @Test fun clearChatNeedsConfirmationAndMentionsPreservedContent() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "clear-chat-ui-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val clearing = mutableStateOf(false)
        val visible = mutableStateOf(true)
        var clears = 0
        try {
            compose.setContent {
                AdmhTheme { CompositionLocalProvider(LocalContext provides context) {
                    if (visible.value) DangerZone(clearInProgress = clearing.value, onClearConversation = { clears++; true })
                } }
            }
            val title = appText(R.string.clear_chat_history)
            val confirm = compose.onNode(hasText(title) and hasAnyAncestor(isDialog()))
            val action = compose.onNode(hasText(title) and !hasAnyAncestor(isDialog()))
            action.performClick()
            compose.onNodeWithText(appText(R.string.clear_chat_history_confirm)).assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.clear_chat_history_warning)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(0, clears) }
            compose.onNodeWithText(appText(R.string.cancel)).performClick()
            confirm.assertDoesNotExist()
            compose.runOnIdle { assertEquals(0, clears) }
            action.performClick()
            compose.runOnIdle { clearing.value = true }
            confirm.assertIsNotEnabled()
            compose.runOnIdle { visible.value = false }
            action.assertDoesNotExist()
            compose.runOnIdle { visible.value = true }
            action.assertIsNotEnabled()
            compose.runOnIdle { clearing.value = false }
            action.performClick()
            confirm.performClick()
            compose.runOnIdle { assertEquals(1, clears) }
            confirm.assertDoesNotExist()
        } finally {
            RecordingDatabase.get(context).close()
            root.deleteRecursively()
        }
    }

}
