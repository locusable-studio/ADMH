package com.locusable.cuip

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.ui.theme.CuipTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

class AssistantImprovementsTest {
    @get:Rule val compose = createComposeRule()
    @Test fun classificationMarkerDisappearsAndArchivedReminderHasNoTimeBadge() {
        var pending by mutableStateOf(true)
        val record = SavedRecording("preview", File("unused"), "测试记录", 0, category = "pending", aiState = "pending")
        compose.setContent { CuipTheme { Column {
            CapsuleSummary(if (pending) record else record.copy(category = "note", aiState = "ready"))
            RecordContent(record.copy(category = "todo", aiState = "ready", archived = true,
                reminderText = "买牛奶", reminderAt = System.currentTimeMillis() + 3600000, reminderState = "scheduled"))
        } } }
        compose.onNodeWithContentDescription("正在分类").assertExists()
        compose.onNodeWithText("已归档 · 不再提醒").assertIsDisplayed()
        compose.onNodeWithText("提醒", substring = false).assertDoesNotExist()
        compose.runOnIdle { pending = false }
        compose.onNodeWithContentDescription("正在分类").assertDoesNotExist()
    }
    @Test fun autoRecordingCanBeDisabledAndDefaultTimeCanBeEdited() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val previous = AssistantPreferences.load(context)
        try {
            AssistantPreferences.save(context, previous.copy(autoRecord = true))
            compose.setContent { CuipTheme { Column { VoiceOptions(); ReminderOptions() } } }
            compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
                File(context.cacheDir, "assistant-options.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
            compose.onNodeWithText("打开助理时自动录音").performClick()
            compose.runOnIdle { assertFalse(AssistantPreferences.load(context).autoRecord) }
            compose.onNodeWithText("未指定日期时").performClick()
            compose.onNodeWithText("明天", substring = false).performClick()
            compose.runOnIdle { assertEquals(com.locusable.cuip.reminders.DefaultReminderDay.TOMORROW, AssistantPreferences.load(context).reminder.day) }
            compose.onNodeWithText("未指定时刻时").performClick()
            onView(isAssignableFrom(android.widget.TimePicker::class.java)).check(matches(isDisplayed()))
            onView(withId(android.R.id.button1)).check(matches(isDisplayed()))
            onView(withId(android.R.id.button2)).perform(click())
        } finally { AssistantPreferences.save(context, previous) }
    }
}
