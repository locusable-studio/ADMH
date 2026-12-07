package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.ui.memory.MemoryTopicCard
import com.locusable.admh.ui.memory.TopicTranscriptScreen
import com.locusable.admh.ui.theme.AdmhTheme
import java.nio.file.Files
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoryTopicCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun badgeStaysUntilTopicReviewFinishes() {
        val draft = MemoryTopic("draft", "", "", 1_000, 2_000, 1, provisionalTitle = "测试手机壳")
        val topic = mutableStateOf(draft)
        val showSources = mutableStateOf(false)
        val badge = compose.onNodeWithText(appText(R.string.memory_topic_organizing), useUnmergedTree = true)
        val hint = compose.onNodeWithText(appText(R.string.memory_topic_organizing_hint))
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "topic-card-ui-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        try {
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        if (showSources.value) {
                            TopicTranscriptScreen(topic.value, hideShort = false, day = null,
                                title = topic.value.displayTitle, time = "17:30", onDismiss = { showSources.value = false })
                        } else {
                            Column { MemoryTopicCard(topic.value) { showSources.value = true } }
                        }
                    }
                }
            }
            badge.assertIsDisplayed()
            hint.assertDoesNotExist()
            compose.onNodeWithText(draft.displayTitle).performClick()
            badge.assertIsDisplayed()
            hint.assertIsDisplayed()

            compose.runOnIdle { topic.value = draft.copy(closed = true, title = "测试手机壳") }
            badge.assertIsDisplayed()
            hint.assertIsDisplayed()

            val reviewed = draft.copy(closed = true, title = "手机壳发光测试", summary = "在暗处测试，确认手机壳不发光。")
            compose.runOnIdle { topic.value = reviewed }
            badge.assertDoesNotExist()
            hint.assertDoesNotExist()
            compose.runOnIdle { showSources.value = false }
            compose.onNodeWithText(reviewed.title).assertIsDisplayed()
            compose.onNodeWithText(reviewed.summary).assertIsDisplayed()
            badge.assertDoesNotExist()

            compose.runOnIdle { topic.value = reviewed.copy(clipped = true) }
            compose.onNodeWithText(appText(R.string.memory_topic_untitled)).assertIsDisplayed()
            compose.onNodeWithText(reviewed.summary).assertDoesNotExist()
            badge.assertDoesNotExist()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }
}
