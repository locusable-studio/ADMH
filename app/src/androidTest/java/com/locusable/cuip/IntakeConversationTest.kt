package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.RecordingDatabase
import com.locusable.cuip.speech.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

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

    @Test fun cancellingAClarificationEndsIntakeWithoutPublishingOrChangingCards() = runBlocking {
        isolated { context ->
            val kept = CardRepository.save(context, FloatArray(160), "保留的笔记")!!
            CardRepository.update(context, kept) { it.put("aiState", "ready").put("category", "note") }
            val id = CardRepository.save(context, FloatArray(160), "明天取快递")!!
            CardRepository.update(context, id) {
                it.put("aiState", "needs_confirmation").put("intakeReview",
                    JSONObject().put("question", "明天几点？"))
            }
            val waiting = CardRepository.get(context, id)!!
            ConversationCoordinator.appendConversation(context, id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", FloatArray(160), "算了，不记了")
            val record = CardRepository.get(context, id)!!
            val result = IntakeAgent(
                next = { """{"tool":"cancel","quote":"算了，不记了"}""" },
                search = { error("Cancellation cannot change cards") },
                review = { _, _, _ -> error("Cancellation needs no extraction") },
            ).run(record.text, ConversationCoordinator.modelMessages(context, record), allowReply = false)
            assertTrue(IntakeCommitter.commitIntake(context, record, result))
            assertFalse(IntakeCommitter.commitIntake(context, record, result))
            assertNull(ConversationCoordinator.conversation(context))
            assertEquals(listOf(kept), CardRepository.list(context).map { it.id })
            assertEquals(appText(R.string.operation_cancelled), ConversationCoordinator.messages(context).last().text)
        }
    }

    @Test fun mixedCreateAndUpdatePublishOneCompleteResultAndCannotReplay() = runBlocking {
        isolated { context ->
            val target = CardRepository.save(context, FloatArray(160), "旧正文")!!
            CardRepository.update(context, target) { it.put("aiState", "ready").put("category", "note") }
            val old = CardRepository.get(context, target)!!
            val updateText = "把旧笔记改成新正文。"
            val createText = "另外保存新的笔记。"
            val id = CardRepository.save(context, FloatArray(160), updateText + createText)!!
            val record = CardRepository.get(context, id)!!
            val update = JSONObject().put("text", updateText).put("category", "note")
                .put("sourceStart", 0).put("sourceEnd", updateText.length).put("operation", "update")
                .put("patch", JSONObject().put("text", "新正文"))
                .put("memoryReference", JSONObject().put("id", target).put("revision", old.revision))
            val create = JSONObject().put("text", createText).put("category", "note").put("noteText", "新的笔记")
                .put("sourceStart", updateText.length).put("sourceEnd", record.text.length)
            assertTrue(IntakeCommitter.commitIntake(context, record, listOf(update, create)))
            val messages = ConversationCoordinator.messages(context)
            assertEquals(2, messages.size)
            val result = messages.last().text
            assertTrue(result.contains("旧正文") && result.contains("新正文") && result.contains("新的笔记"))
            assertEquals(2, result.lines().size)
            assertFalse(IntakeCommitter.commitIntake(context, record, listOf(update, create)))
            assertEquals(messages, ConversationCoordinator.messages(context))
        }
    }

    @Test fun completedContextKeepsRolesAndReplyDoesNotCreateCard() = runBlocking {
        isolated { context ->
            val first = JSONObject().put("id", "first").put("createdAt", System.currentTimeMillis())
                .put("text", "明天下午三点取快递")
            ConversationCoordinator.rememberResult(context, first, "已保存：明天下午三点取快递")
            val history = ConversationCoordinator.history(context)
            assertEquals(2, history.length())
            val id = CardRepository.save(context, FloatArray(160), "是的",
                conversationHistory = history.toString())!!
            val record = CardRepository.get(context, id)!!
            val messages = ConversationCoordinator.modelMessages(context, record)
            assertEquals(3, messages.length())
            assertEquals("assistant", messages.getJSONObject(1).getString("role"))
            assertEquals("是的", messages.getJSONObject(2).getString("content"))
            val agent = IntakeAgent(
                next = { input ->
                    assertEquals(messages.toString(), input.toString())
                    """{"tool":"reply","message":"好的。"}"""
                },
                search = { error("Acknowledgement must not recall or mutate") },
                review = { _, _, _ -> error("No card to review") },
            )
            val drafts = agent.run(record.text, messages)
            assertTrue(IntakeCommitter.commitIntake(context, record, drafts))
            assertTrue(CardRepository.get(context, id)!!.archived)
            assertFalse(CardRepository.list(context).any { it.id == id })
            assertEquals("好的。", ConversationCoordinator.operationNotice.value?.message)
            ConversationCoordinator.closeConversation(context)
            assertEquals(0, ConversationCoordinator.history(context).length())
        }
    }

    @Test fun replyCannotDropAnUnfinishedClarification() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "明天取快递")!!
            CardRepository.update(context, id) {
                it.put("conversationTurns", JSONArray().put(JSONObject()
                    .put("text", "明天取快递").put("at", System.currentTimeMillis())))
            }
            val record = CardRepository.get(context, id)!!
            try {
                IntakeCommitter.commitIntake(context, record, listOf(JSONObject()
                    .put("text", record.text).put("conversationReply", "好的")))
                fail("Unfinished intake must not be discarded")
            } catch (_: IllegalStateException) { }
            assertFalse(CardRepository.get(context, id)!!.archived)
        }
    }

    @Test fun existingConversationTableMigratesWithoutLosingAnswers() = runBlocking {
        isolated { context ->
            val path = File(context.filesDir, "cuip.db")
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("CREATE TABLE conversation_turn (source_id TEXT NOT NULL, position INTEGER NOT NULL, id TEXT, text TEXT NOT NULL, at INTEGER NOT NULL, PRIMARY KEY(source_id, position))")
                db.execSQL("INSERT INTO conversation_turn VALUES (?, ?, ?, ?, ?)", arrayOf("old", 0, "turn", "明天", 1))
                db.version = 2
            }
            val db = RecordingDatabase.get(context).readableDatabase
            assertEquals(3, db.version)
            db.rawQuery("SELECT text, replyTo FROM conversation_turn", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("明天", it.getString(0))
                assertEquals("", it.getString(1))
            }
        }
    }

    @Test fun exhaustedRepairIsAnErrorNotAQuestionOrPublishedCard() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "明天取快递")!!
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val pending = CardRepository.get(context, id)!!
            val result = IntakeReview.unresolved(pending.text, emptyList(), IntakeVerdict("continue", "time"))
            assertTrue(IntakeCommitter.commitIntake(context, pending, result))
            val failed = CardRepository.get(context, id)!!
            assertEquals("error", failed.aiState)
            assertFalse(failed.intakeComplete)
        }
    }

    @Test fun dismissedConversationStaysHiddenAndNextRecordingStartsFresh() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "明天取快递")!!
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
            assertEquals(id, ConversationCoordinator.conversation(context)?.id)
            ConversationCoordinator.closeConversation(context)
            assertNull(ConversationCoordinator.conversation(context))
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            assertNull(ConversationCoordinator.conversation(context))
            val nextId = "${System.currentTimeMillis() + 1000}-${UUID.randomUUID()}"
            CardRepository.save(context, FloatArray(160), "钥匙在桌上", nextId)
            CardRepository.update(context, nextId) { it.put("aiState", "pending") }
            assertEquals(nextId, ConversationCoordinator.conversation(context)?.id)
            assertEquals("明天取快递", CardRepository.get(context, id)?.text)
            CardRepository.update(context, id) { it.put("aiState", "ready") }
            assertTrue(CardRepository.list(context).any { it.id == id && it.intakeComplete && !it.archived })
        }
    }

    @Test fun clarifiedConversationPublishesOnlyAfterAcceptanceAndKeepsAllAudio() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160) { 0.1f }, "那天提醒我还钱")!!
            CardRepository.update(context, id) { it.put("aiState", "pending") }
            val first = CardRepository.get(context, id)!!
            val deferred = IntakeReview.unresolved(first.text, emptyList(), IntakeVerdict("clarify", "time", question = "哪一天几点还钱？"))
            assertTrue(IntakeCommitter.commitIntake(context, first, deferred))
            val waiting = ConversationCoordinator.conversation(context)!!
            assertFalse(waiting.intakeComplete)
            assertEquals("哪一天几点还钱？", ConversationCoordinator.conversationIssue(context, id))
            assertTrue(CardRepository.indexedSearch(context, "还钱", "").first.isEmpty())
            val turn = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertEquals(id, ConversationCoordinator.appendConversation(context, id, waiting.revision, turn, FloatArray(320) { 0.2f }, "明天下午三点"))
            val turns = JSONArray(ConversationCoordinator.conversationContext(context, id))
            assertEquals("哪一天几点还钱？", turns.getJSONObject(1).getString("replyTo"))
            val combined = CardRepository.get(context, id)!!
            assertEquals("那天提醒我还钱\n明天下午三点", combined.text)
            assertEquals(44L + 480 * 2, combined.audio.length())
            assertEquals(1, CardRepository.list(context).size)
            assertFalse(combined.intakeComplete)
            assertEquals(id, ConversationCoordinator.appendConversation(context, id, waiting.revision, turn, FloatArray(320), "明天下午三点"))
            assertEquals(combined.revision, CardRepository.get(context, id)!!.revision)
            assertEquals(combined.audio.length(), CardRepository.get(context, id)!!.audio.length())
            val commands = ArrayDeque(listOf(JSONObject().put("tool", "stage").put("text", combined.text).toString(), "{\"tool\":\"finish\"}"))
            val accepted = IntakeAgent(next = { commands.removeFirst() }, search = { emptyList() },
                extract = { _, _ -> JSONObject().put("category", "todo").put("reminderText", "还钱")
                    .put("reminderAt", System.currentTimeMillis() + 86400000).put("reminderState", "scheduled") },
                review = { _, _, _ -> IntakeVerdict("complete", "none") }).run(combined.text)
            assertTrue(IntakeCommitter.commitIntake(context, combined, accepted))
            assertNull(ConversationCoordinator.conversation(context))
            assertTrue(CardRepository.get(context, id)!!.intakeComplete)
            assertEquals(2, JSONArray(ConversationCoordinator.conversationContext(context, id)).length())
            assertEquals(id, CardRepository.indexedSearch(context, "还钱", "").first.single().id)
            CardRepository.delete(context, id)
            assertFalse(combined.audio.exists())
        }
    }

    @Test fun staleReplyDoesNotModifyAcceptedConversation() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, floatArrayOf(.1f), "原文")!!
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
            val waiting = CardRepository.get(context, id)!!
            CardRepository.update(context, id) { it.put("aiState", "ready") }
            assertTrue(runCatching { ConversationCoordinator.appendConversation(context, id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(.2f), "补充") }.isFailure)
            assertEquals("原文", CardRepository.get(context, id)!!.text)
        }
    }

    @Test fun recoveryReusesPersistedConversationBindingWithoutDuplicatingReply() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(8000) { .1f }, "那天提醒我还钱")!!
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
            val waiting = CardRepository.get(context, id)!!
            val draft = RecordingDraft.begin(context, waiting)
            try {
                val pcm = ShortArray(8000) { 3276 }
                val samples = FloatArray(pcm.size) { pcm[it] / 32768f }
                draft.append(pcm, pcm.size); draft.finishAudio()
                draft.recognize(samples) { "明天下午三点" }
                ConversationCoordinator.appendConversation(context, id, waiting.revision, draft.id, samples, "明天下午三点")
                val length = CardRepository.get(context, id)!!.audio.length()
                RecordingDraft.release(draft.id)
                assertTrue(RecordingDraft.recoverOne(context, draft.id) { error("must reuse persisted transcript") })
                assertEquals(length, CardRepository.get(context, id)!!.audio.length())
                assertEquals(1, CardRepository.list(context).size)
                assertEquals(2, JSONArray(ConversationCoordinator.conversationContext(context, id)).length())
            } finally {
                RecordingDraft.release(draft.id)
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork("recover-recording-${draft.id}")
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork("analyze-$id")
            }
        }
    }

    @Test fun reminderWithoutTimeCannotPassEvenIfModelApproves() = runBlocking {
        var calls = 0
        val result = IntakeAgent(next = {
            if (calls++ % 2 == 0) JSONObject().put("tool", "stage").put("text", "那天提醒我还钱").toString()
            else JSONObject().put("tool", "finish").toString()
        }, search = { emptyList() },
            extract = { _, _ -> JSONObject().put("category", "todo").put("reminderText", "还钱").put("reminderAt", 0).put("reminderState", "needs_time") },
            review = { _, _, _ -> IntakeVerdict("complete", "none") }).run("那天提醒我还钱")
        assertEquals("error", result.single().getString("aiState"))
        assertEquals("continue", result.single().getJSONObject("intakeReview").getString("completion"))
        assertEquals(4, calls)
    }
}
