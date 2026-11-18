package com.locusable.admh

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.data.settings.AssistantPreferences
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.cards.RecordContent
import com.locusable.admh.ui.settings.VoiceOptions
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AssistantImprovementsTest {
    @get:Rule val compose = createComposeRule()
    @Test fun classificationMarkerDisappearsAndArchivedReminderHasNoTimeBadge() {
        var pending by mutableStateOf(true)
        val record = CardRecord("preview", File("unused"), "测试记录", 0, category = "pending", aiState = "pending")
        compose.setContent { AdmhTheme { Column {
            if (pending) com.locusable.admh.ui.cards.ClassificationIndicator()
            RecordContent(record.copy(category = "todo", aiState = "ready", archived = true,
                reminderText = "买牛奶", reminderAt = System.currentTimeMillis() + 3600000, reminderState = "scheduled"))
        } } }
        compose.onNodeWithContentDescription("正在分类").assertExists()
        compose.onNodeWithText("已归档 · 不再提醒").assertIsDisplayed()
        compose.onNodeWithText("提醒", substring = false).assertDoesNotExist()
        compose.runOnIdle { pending = false }
        compose.onNodeWithContentDescription("正在分类").assertDoesNotExist()
    }
    @Test fun autoRecordingCanBeDisabled() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = AssistantPreferences.load(context)
        try {
            AssistantPreferences.save(context, previous.copy(autoRecord = true))
            compose.setContent { AdmhTheme { Column { VoiceOptions() } } }
            compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
                File(context.cacheDir, "assistant-options.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            compose.onNodeWithText("打开助理时自动录音").performClick()
            compose.runOnIdle { assertFalse(AssistantPreferences.load(context).autoRecord) }
        } finally { AssistantPreferences.save(context, previous) }
    }
}
