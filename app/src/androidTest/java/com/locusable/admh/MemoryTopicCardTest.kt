package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.ItemLocation
import com.locusable.admh.domain.card.MeasurementEntry
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.speaker.SpeakerMatch
import com.locusable.admh.speaker.SpeakerModelStore
import com.locusable.admh.speaker.SpeakerStore
import com.locusable.admh.ui.library.NoteLibraryScreen
import com.locusable.admh.ui.memory.MemoryTimelineScreen
import com.locusable.admh.ui.memory.MemoryTopicCard
import com.locusable.admh.ui.memory.TopicTranscriptScreen
import com.locusable.admh.ui.settings.SettingsScaffold
import com.locusable.admh.ui.theme.AdmhTheme
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MemoryTopicCardTest {
    @get:Rule val compose = createComposeRule()

    @Test fun measurementRecollectionDisplaysFirstPersonSupportingText() {
        val record = CardRecord("measurement", File("unused"), "我测得的水温是 22 °C。", System.currentTimeMillis(),
            category = "measurement", title = "水温", measurementEntry = MeasurementEntry("水温", "22", "°C"),
            memorySources = listOf("source"))
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "measurement-voice-ui-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        try {
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        SettingsScaffold { padding ->
                            NoteLibraryScreen(listOf(record), false, padding, onArchive = {}, onBack = {})
                        }
                    }
                }
            }
            compose.onNodeWithText(record.text, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText("22 °C", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    @Test fun participationFollowsOnlyLinkedSourcesAndRefreshesWhenVoiceprintChanges() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "participation-ui-").toFile()
        val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
        val day = LocalDate.now()
        fun at(hour: Int, minute: Int) = day.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val self = SpeakerStore.SELF_ID
        fun row(id: String, start: Long, text: String, speakerId: String? = null, status: String = "other") =
            MemorySegment(id, "test", start, start + 1_000, text, SpeakerMatch(speakerId, status))
        val rows = listOf(
            row("agenda", at(10, 20), "需要准备哪些分享材料？先写好大纲，周五一起过一遍。", "peer", "matched"),
            row("aside", at(10, 21), "我去倒杯水。", self, "matched"),
            row("slides", at(10, 22), "投影设备也要提前检查。"),
            row("decision", at(14, 5), "备用钥匙平时放哪里？放在玄关抽屉。"),
            row("reply", at(14, 6), "好，那我把备用钥匙放进玄关左侧的抽屉。", status = "unidentified"),
            row("overlap", at(14, 7), "同时有人说话。", self, "overlap"),
        )
        val item = CardRecord("key", File(root, "test.wav"), "备用钥匙在玄关左侧的抽屉。", at(14, 6),
            category = "item", items = listOf(ItemLocation("备用钥匙", "玄关左侧的抽屉")), memorySources = listOf("reply"))
        val note = item.copy(id = "note", category = "note", text = "把备用钥匙统一放在玄关抽屉。",
            title = "备用钥匙收纳约定", createdAt = at(14, 5), memorySources = listOf("decision", "overlap", "missing"))
        val manual = note.copy(id = "manual", title = "相机保养", text = "周末给相机充电。", createdAt = at(9, 0), memorySources = emptyList())
        val title = "确定备用钥匙的存放位置"
        val otherTitle = "准备周五的分享材料"
        val showTopics = mutableStateOf(true)
        val allSourceIds = rows.map { it.id }.toSet() + "missing"
        try {
            runBlocking {
                SessionStore.locked(context) { db ->
                    for (id in listOf(self, "peer")) {
                        db.execSQL("INSERT INTO speaker_profile VALUES (?,?,'',?,?,0)",
                            arrayOf(id, id, SpeakerModelStore.VERSION, if (id == self) 1 else 0))
                    }
                }
                rows.forEach { MemoryStore.save(context, it) }
                MemoryTopics.commit(context, TopicBatch(rows), listOf(
                    TopicDraft(listOf("agenda", "slides"), provisionalTitle = otherTitle),
                    TopicDraft(listOf("decision", "reply"), provisionalTitle = title),
                )) { execSQL("UPDATE memory_topic SET title=?,summary=?,closed=1 WHERE id='decision'",
                    arrayOf(title, "一起确认把备用钥匙放在玄关左侧的抽屉，方便全家取用。")) }
                assertEquals(setOf("aside"), MemoryStore.matchedSelfSourceIds(context, allSourceIds))
            }
            compose.setContent {
                AdmhTheme {
                    CompositionLocalProvider(LocalContext provides context) {
                        if (showTopics.value) MemoryTimelineScreen(onBack = {})
                        else SettingsScaffold { padding ->
                            NoteLibraryScreen(listOf(item, note, manual), false, padding, onArchive = {}, onBack = {})
                        }
                    }
                }
            }
            val participation = hasText(appText(R.string.memory_self_participation))
            val badge = compose.onNode(participation, useUnmergedTree = true)
            fun waitForText(text: String) = compose.waitUntil(5_000) {
                compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            waitForText(otherTitle)
            badge.assertDoesNotExist()
            runBlocking {
                SessionStore.locked(context) { db ->
                    db.execSQL("UPDATE ambient_memory SET speaker_id=?,speaker_status='matched' WHERE id='reply'", arrayOf(self))
                }
                MemoryStore.changes.value++
                assertEquals(setOf("aside", "reply"), MemoryStore.matchedSelfSourceIds(context, allSourceIds))
            }
            waitForText(appText(R.string.memory_self_participation))
            badge.assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.memory_topic_organizing), useUnmergedTree = true).assertIsDisplayed()
            savePreview(app, "topics")

            compose.runOnIdle { showTopics.value = false }
            waitForText(appText(R.string.memory_self_participation))
            compose.onNode(participation and hasAnyAncestor(hasTestTag("note-key")), useUnmergedTree = true).assertIsDisplayed()
            badge.assertIsDisplayed()
            compose.onNodeWithText(note.title, useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(manual.title, useUnmergedTree = true).assertIsDisplayed()
            savePreview(app, "recollections")

            runBlocking { SpeakerStore.deleteSelf(context) }
            compose.waitUntil(5_000) { compose.onAllNodes(participation, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
            compose.runOnIdle { showTopics.value = true }
            waitForText(otherTitle)
            badge.assertDoesNotExist()
        } finally {
            RecordStorage.database(context).close()
            root.deleteRecursively()
        }
    }

    private fun savePreview(app: Context, name: String) {
        if (InstrumentationRegistry.getArguments().getString("participationPreview") != "true") return
        File(app.cacheDir, "participation-$name.png").outputStream().use {
            check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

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
                            Column { MemoryTopicCard(topic.value, hasSelfParticipation = true) { showSources.value = true } }
                        }
                    }
                }
            }
            badge.assertIsDisplayed()
            compose.onNodeWithText(appText(R.string.memory_self_participation), useUnmergedTree = true).assertIsDisplayed()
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
