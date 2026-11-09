package com.locusable.cuip

import com.locusable.cuip.data.RecordingStore

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.speech.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class IntakeConversationTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "conversation-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "backup").apply { mkdirs() }
        }
        try { block(context) } finally { root.deleteRecursively() }
    }

    @Test fun clarifiedConversationPublishesOnlyAfterAcceptanceAndKeepsAllAudio() = runBlocking {
        isolated { context ->
            val id = RecordingStore.save(context, FloatArray(160) { 0.1f }, "那天提醒我还钱")!!
            RecordingStore.update(context, id) { it.put("aiState", "pending") }
            val first = RecordingStore.get(context, id)!!
            val deferred = IntakeReview.unresolved(first.text, emptyList(), IntakeVerdict("clarify", "time"))
            assertTrue(RecordingStore.commitIntake(context, first, deferred))
            val waiting = RecordingStore.conversation(context)!!
            assertFalse(waiting.intakeComplete)
            assertEquals("time", RecordingStore.conversationIssue(context, id))
            assertTrue(RecordingStore.indexedSearch(context, "还钱", "").first.isEmpty())
            val turn = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertEquals(id, RecordingStore.appendConversation(context, id, waiting.revision, turn, FloatArray(320) { 0.2f }, "明天下午三点"))
            val combined = RecordingStore.get(context, id)!!
            assertEquals("那天提醒我还钱\n明天下午三点", combined.text)
            assertEquals(44L + 480 * 2, combined.audio.length())
            assertEquals(1, RecordingStore.list(context).size)
            assertFalse(combined.intakeComplete)
            assertEquals(id, RecordingStore.appendConversation(context, id, waiting.revision, turn, FloatArray(320), "明天下午三点"))
            assertEquals(combined.revision, RecordingStore.get(context, id)!!.revision)
            assertEquals(combined.audio.length(), RecordingStore.get(context, id)!!.audio.length())
            val commands = ArrayDeque(listOf(JSONObject().put("tool", "stage").put("text", combined.text).toString(), "{\"tool\":\"finish\"}"))
            val accepted = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() },
                extract = { _, _ -> JSONObject().put("category", "todo").put("reminderText", "还钱")
                    .put("reminderAt", System.currentTimeMillis() + 86400000).put("reminderState", "scheduled") },
                review = { _, _, _ -> IntakeVerdict("complete", "none") }).run(combined.text)
            assertTrue(RecordingStore.commitIntake(context, combined, accepted))
            assertNull(RecordingStore.conversation(context))
            assertTrue(RecordingStore.get(context, id)!!.intakeComplete)
            assertEquals(2, JSONArray(RecordingStore.conversationContext(context, id)).length())
            assertEquals(id, RecordingStore.indexedSearch(context, "还钱", "").first.single().id)
            RecordingStore.delete(context, id)
            assertFalse(combined.audio.exists())
        }
    }

    @Test fun staleReplyDoesNotModifyAcceptedConversation() = runBlocking {
        isolated { context ->
            val id = RecordingStore.save(context, floatArrayOf(.1f), "原文")!!
            RecordingStore.update(context, id) { it.put("aiState", "needs_confirmation") }
            val waiting = RecordingStore.get(context, id)!!
            RecordingStore.update(context, id) { it.put("aiState", "ready") }
            assertTrue(runCatching { RecordingStore.appendConversation(context, id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(.2f), "补充") }.isFailure)
            assertEquals("原文", RecordingStore.get(context, id)!!.text)
        }
    }

    @Test fun recoveryReusesPersistedConversationBindingWithoutDuplicatingReply() = runBlocking {
        isolated { context ->
            val id = RecordingStore.save(context, FloatArray(8000) { .1f }, "那天提醒我还钱")!!
            RecordingStore.update(context, id) { it.put("aiState", "needs_confirmation") }
            val waiting = RecordingStore.get(context, id)!!
            val draft = RecordingDraft.begin(context, waiting)
            try {
                val pcm = ShortArray(8000) { 3276 }
                val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
                draft.append(pcm, pcm.size); draft.finishAudio()
                draft.recognize(samples) { "明天下午三点" }
                RecordingStore.appendConversation(context, id, waiting.revision, draft.id, samples, "明天下午三点")
                val length = RecordingStore.get(context, id)!!.audio.length()
                RecordingDraft.release(draft.id)
                assertTrue(RecordingDraft.recoverOne(context, draft.id) { error("must reuse persisted transcript") })
                assertEquals(length, RecordingStore.get(context, id)!!.audio.length())
                assertEquals(1, RecordingStore.list(context).size)
                assertEquals(2, JSONArray(RecordingStore.conversationContext(context, id)).length())
            } finally {
                RecordingDraft.release(draft.id)
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork("recover-recording-${draft.id}")
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork("analyze-$id")
            }
        }
    }

    @Test fun reminderWithoutTimeCannotPassEvenIfModelApproves() = runBlocking {
        val commands = ArrayDeque(listOf("{\"tool\":\"stage\",\"text\":\"那天提醒我还钱\"}", "{\"tool\":\"finish\"}"))
        val result = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() },
            extract = { _, _ -> JSONObject().put("category", "todo").put("reminderText", "还钱").put("reminderAt", 0).put("reminderState", "needs_time") },
            review = { _, _, _ -> IntakeVerdict("complete", "none") }).run("那天提醒我还钱")
        assertEquals("needs_confirmation", result.single().getString("aiState"))
        assertEquals("time", result.single().getJSONObject("intakeReview").getString("issue"))
    }
}
