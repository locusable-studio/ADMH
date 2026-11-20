package com.locusable.admh

import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.ui.memory.TopicTranscriptScreen
import org.junit.Rule
import org.junit.Test

class TopicDetailsNavigationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun onlyMatchedSelfUsesTheOutgoingBubble() {
        val own = com.locusable.admh.domain.memory.MemorySegment(
            "self", "fixture", 0, 1, "本人原文",
            speaker = com.locusable.admh.speaker.SpeakerMatch(id = "self", status = "matched"),
            speakerIsSelf = true,
        )
        val other = own.copy(id = "other", text = "他人原文",
            speaker = own.speaker.copy(id = "other"), speakerIsSelf = false)
        val unknown = own.copy(id = "unknown", text = "未知原文",
            speaker = own.speaker.copy(status = "unidentified"))
        compose.setContent {
            MaterialTheme {
                Column {
                    listOf(own, other, unknown).forEach { row ->
                        com.locusable.admh.ui.memory.MemoryTranscriptContent(row,
                            speakerRecognition = true, showAudioTags = false)
                    }
                }
            }
        }
        val ownBounds = compose.onNodeWithText(own.text).getUnclippedBoundsInRoot()
        val otherBounds = compose.onNodeWithText(other.text).getUnclippedBoundsInRoot()
        val unknownBounds = compose.onNodeWithText(unknown.text).getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue(ownBounds.left > otherBounds.left)
        org.junit.Assert.assertEquals(otherBounds.left, unknownBounds.left)
    }

    @Test fun eachBubbleShowsMetadataAboveItsTextAcrossSessions() {
        val tags = com.locusable.admh.domain.memory.AudioTags("neutral", "speech")
        val first = com.locusable.admh.domain.memory.MemorySegment("first", "one", 1000, 2000, "第一句",
            audioTags = tags, speaker = com.locusable.admh.speaker.SpeakerMatch(status = "unidentified"))
        val second = first.copy(id = "second", startedAt = 3000, endedAt = 4000, text = "第二句")
        val third = second.copy(id = "third", sessionId = "two", text = "第三句")
        val rows = listOf(second, first, third)
        compose.setContent {
            MaterialTheme {
                Column {
                    rows.forEach { segment ->
                        com.locusable.admh.ui.memory.MemoryTranscriptContent(segment,
                            speakerRecognition = true, showAudioTags = true, flowZone = java.time.ZoneOffset.UTC)
                    }
                }
            }
        }
        rows.forEach { compose.onNodeWithText(it.text).assertIsDisplayed() }
        val metadata = compose.onAllNodesWithText("${appText(R.string.speaker_unknown)} · 00:00")
        metadata.assertCountEquals(3)
        rows.forEachIndexed { index, segment ->
            val headerBounds = metadata[index].getUnclippedBoundsInRoot()
            val bubbleTextBounds = compose.onNodeWithText(segment.text).getUnclippedBoundsInRoot()
            org.junit.Assert.assertTrue(headerBounds.bottom <= bubbleTextBounds.top)
            if (index > 0) {
                val previous = rows[index - 1]
                val previousBounds = compose.onNodeWithText(previous.text).getUnclippedBoundsInRoot()
                org.junit.Assert.assertTrue(previousBounds.bottom <= headerBounds.top)
            }
        }
        compose.onAllNodesWithContentDescription(appText(R.string.audio_event_tag, appText(R.string.audio_event_speech)))
            .assertCountEquals(3)
    }

    @Test fun featureSwitchHidesAndRestoresAudioTagsWithoutHidingTranscript() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val root = java.io.File(app.cacheDir, "audio-tags-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val context = object : android.content.ContextWrapper(app) {
            override fun getFilesDir() = root
        }
        try {
            val memory = com.locusable.admh.domain.memory.MemorySegment("tagged", "fixture", 0, 1, "一条转写",
                audioTags = com.locusable.admh.domain.memory.AudioTags("neutral", "speech"))
            compose.setContent {
                CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides context) {
                    MaterialTheme {
                        androidx.compose.foundation.layout.Column {
                            com.locusable.admh.ui.memory.MemoryTranscriptContent(memory, speakerRecognition = false)
                            com.locusable.admh.ui.settings.MemoryDisplaySettings()
                        }
                    }
                }
            }
            val emotion = compose.onNodeWithContentDescription(appText(R.string.audio_emotion_tag, appText(R.string.audio_emotion_neutral)))
            val sound = compose.onNodeWithContentDescription(appText(R.string.audio_event_tag, appText(R.string.audio_event_speech)))
            val toggle = compose.onNodeWithText(appText(R.string.show_audio_tags))
            emotion.assertIsDisplayed()
            sound.assertIsDisplayed()
            toggle.performClick()
            emotion.assertDoesNotExist()
            sound.assertDoesNotExist()
            compose.onNodeWithText(memory.text).assertIsDisplayed()
            toggle.performClick()
            emotion.assertIsDisplayed()
            sound.assertIsDisplayed()
        } finally {
            root.deleteRecursively()
        }
    }

@Test fun summaryAreaOpensTopicAndDetailsHaveSearch() {
    var open by mutableStateOf(false)
    val topic = MemoryTopic("navigation-fixture", "测试主题", "点击摘要进入", 0, 1, 0)
    compose.setContent { MaterialTheme {
        if (open) TopicTranscriptScreen(topic, false, null, "测试主题", "10:00–10:15") { open = false }
        else com.locusable.admh.ui.memory.MemoryTopicCard(topic) { open = true }
    } }
    compose.onNodeWithText("点击摘要进入", substring = true).performClick()
    val search = compose.onNodeWithContentDescription(appText(R.string.collection_search))
    compose.onNodeWithText("点击摘要进入").assertIsDisplayed()
    search.assertIsDisplayed().performTextInput("查询词")
    search.assertTextContains("查询词")
    compose.onNodeWithContentDescription(appText(R.string.clear_search)).performClick()
    search.assertTextContains("")
}

    @Test fun topicDetailsUsePageBackAndSystemBack() {
        var open by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (open) TopicTranscriptScreen(
                    MemoryTopic("navigation-fixture", "测试主题", "", 0, 1, 0),
                    false, null, "测试主题", "10:00–10:15", { open = false })
            }
        }
        compose.onAllNodes(isDialog()).assertCountEquals(0)
        compose.onNodeWithText("测试主题").assertIsDisplayed()
        compose.onNodeWithContentDescription(appText(R.string.back)).assertIsDisplayed().performClick()
        compose.runOnIdle { org.junit.Assert.assertFalse(open); open = true }
        compose.onNodeWithText("测试主题").assertIsDisplayed()
        androidx.test.espresso.Espresso.pressBack()
        compose.runOnIdle { org.junit.Assert.assertFalse(open) }
    }
}
