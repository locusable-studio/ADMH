package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.data.CardRepository
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RecordingStoreTest {
    @Test fun legacyFilesImportWithoutLosingCardsAudioOrPendingConversation() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "legacy-recordings-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        val folder = File(root, "recordings").apply { mkdirs() }
        val shared = "1700000000000-00000000-0000-0000-0000-000000000001"
        val pending = "1700000000001-00000000-0000-0000-0000-000000000002"
        val oldTurn = "1700000000002-00000000-0000-0000-0000-000000000003"
        val nextTurn = "1700000000003-00000000-0000-0000-0000-000000000004"
        try {
            for (id in listOf(shared, pending)) File(folder, "$id.wav").writeBytes(ByteArray(76))
            File(folder, "$shared.json").writeText(JSONObject().put("text", "护照，钥匙")
                .put("cards", JSONArray()
                    .put(JSONObject().put("id", "$shared-c0").put("text", "护照，").put("archived", true))
                    .put(JSONObject().put("id", "$shared-c1").put("text", "钥匙").put("colorIndex", 8))).toString())
            val turnAudio = File(folder, ".conversation-audio/$pending/$oldTurn.wav")
            turnAudio.parentFile!!.mkdirs()
            turnAudio.writeBytes(ByteArray(88))
            File(folder, "$pending.json").writeText(JSONObject().put("text", "提醒我交房租")
                .put("aiState", "needs_confirmation").put("revision", 5).put("conversationAudio", oldTurn)
                .put("intakeReview", JSONObject().put("issue", "time"))
                .put("conversationTurns", JSONArray().put(JSONObject().put("id", oldTurn)
                    .put("text", "提醒我交房租").put("at", 1700000000002L))).toString())
            val cards = CardRepository.list(context).filter { it.sourceId == shared }
            assertEquals(listOf("$shared-c0", "$shared-c1"), cards.map { it.id })
            assertEquals(cards.first().audio, cards.last().audio)
            assertTrue(cards.first().archived)
            assertEquals(8, cards.last().colorIndex)
            assertEquals("time", ConversationCoordinator.conversationIssue(context, pending))
            assertEquals(turnAudio, ConversationCoordinator.conversation(context)!!.audio)
            assertEquals(pending, ConversationCoordinator.appendConversation(context, pending, 5, nextTurn, floatArrayOf(0.1f), "明天下午三点"))
            assertEquals("提醒我交房租\n明天下午三点", CardRepository.get(context, pending)!!.text)
            assertEquals("$shared-c1", CardRepository.indexedSearch(context, "钥匙", "").first.single().id)
            File(folder, "$shared.json").writeText("""{"text":"旧快照"}""")
            assertEquals("钥匙", CardRepository.get(context, "$shared-c1")!!.text)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun deletionRemovesOnlyTheSelectedRecordAndItsAudio() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = CardRepository.save(context, floatArrayOf(0.1f), "删除测试")!!
        val second = CardRepository.save(context, floatArrayOf(0.2f), "保留测试")!!
        try {
            CardRepository.delete(context, first)
            assertFalse(File(context.filesDir, "recordings/$first.wav").exists())
            assertFalse(File(context.filesDir, "recordings/$first.json").exists())
            assertFalse(CardRepository.list(context).any { it.id == first })
            assertTrue(CardRepository.list(context).any { it.id == second })
        } finally {
            CardRepository.delete(context, first)
            CardRepository.delete(context, second)
        }
    }

    @Test fun blankTranscriptDoesNotCreateAnyFiles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "recordings")
        val before = directory.list().orEmpty().toSet()
        assertNull(CardRepository.save(context, floatArrayOf(0.1f), "  \n  "))
        assertEquals(before, directory.list().orEmpty().toSet())
    }

    @Test fun audioAndCorrectedTextSurviveReload() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = CardRepository.save(context, floatArrayOf(-1f, 0f, 1f), "识别后的中文文本")!!
        try {
            val audioOnly = CardRepository.list(context).first { it.id == id }
            val bytes = audioOnly.audio.readBytes()
            assertEquals(50, bytes.size)
            assertEquals("RIFF", String(bytes, 0, 4))
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(16000, buffer.getInt(24))
            assertEquals(-32768, buffer.getShort(44).toInt())
            assertEquals(32767, buffer.getShort(48).toInt())
            assertEquals("识别后的中文文本", CardRepository.list(context).first { it.id == id }.text)
            assertEquals(1, CardRepository.list(context).count { it.id == id })
            assertFalse(File(context.filesDir, "recordings/$id.json").exists())
        } finally {
            CardRepository.delete(context, id)
        }
    }
}
