package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.domain.conversation.ConversationLimit
import com.locusable.admh.speech.RecordingDraft
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ConversationLimitTest {
    private suspend fun isolated(block: suspend (Context) -> Unit) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(base.cacheDir, "turn-limit-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = File(directory, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
        }
        try { block(context) } finally {
            RecordStorage.database(context).sourceIds().forEach { CardRepository.delete(context, it) }
            ConversationCoordinator.closeConversation(context)
            directory.deleteRecursively()
        }
    }

    private fun history(users: Int) = JSONArray().apply {
        repeat(users) { put(JSONObject().put("role", "user").put("content", "发言$it"))
            put(JSONObject().put("role", "assistant").put("content", "回复$it"))
            put(JSONObject().put("role", "tool").put("content", "工具结果$it")) }
    }

    @Test fun onlyUserTurnsCountAndEleventhCannotBeStoredInSameSession() = runBlocking {
        assertEquals(10, ConversationLimit.userTurns(history(10)))
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "第十轮", conversationHistory = history(9).toString())!!
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
            val before = CardRepository.get(context, id)!!
            assertTrue(runCatching { ConversationCoordinator.appendConversation(context, id, before.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", FloatArray(160), "第十一轮") }.isFailure)
            assertEquals(before.revision, CardRepository.get(context, id)!!.revision)
            assertTrue(runCatching { CardRepository.save(context, FloatArray(160), "第十一轮", conversationHistory = history(10).toString()) }.isFailure)
        }
    }

    @Test fun recordingAutomaticallyStartsFreshAndCancelsOldAuthorization() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "第十轮", conversationHistory = history(9).toString())!!
            val previousSession = ConversationCoordinator.confirmationSession
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation")
                .put("operationConfirmation", JSONObject().put("session", previousSession).put("expiresAt", System.currentTimeMillis() + 300000)) }
            val draft = RecordingDraft.begin(context, CardRepository.get(context, id)!!)
            try {
                assertFalse(draft.isFollowup)
                assertNotEquals(previousSession, ConversationCoordinator.confirmationSession)
                assertTrue(CardRepository.get(context, id)!!.archived)
                assertFalse(RecordStorage.metadata(context, id)!!.has("operationConfirmation"))
                val newId = draft.save(context, FloatArray(160), "这是新会话")!!
                val fresh = CardRepository.get(context, newId)!!
                assertNotEquals(id, newId)
                assertEquals(1, ConversationLimit.userTurns(ConversationCoordinator.modelMessages(context, fresh)))
                assertEquals(newId, ConversationCoordinator.conversation(context)?.id)
            } finally {
                draft.discard()
                RecordingDraft.release(draft.id)
                androidx.work.WorkManager.getInstance(context).cancelUniqueWork("recover-recording-${draft.id}")
            }
        }
    }

    @Test fun tenthClarificationReplyIsAllowedAndReplayDoesNotConsumeAnotherTurn() = runBlocking {
        isolated { context ->
            val id = CardRepository.save(context, FloatArray(160), "第九轮", conversationHistory = history(8).toString())!!
            CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
            val record = CardRepository.get(context, id)!!
            assertEquals(record, ConversationCoordinator.prepareNextTurn(context, record))
            val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertEquals(id, ConversationCoordinator.appendConversation(context, id, record.revision, turnId, FloatArray(160), "第十轮"))
            assertEquals(id, ConversationCoordinator.appendConversation(context, id, record.revision, turnId, FloatArray(160), "第十轮"))
            assertEquals(10, ConversationLimit.userTurns(ConversationCoordinator.modelMessages(context, CardRepository.get(context, id)!!)))
        }
    }
@Test fun recoveredTenthRecordingIsIdempotentInsteadOfStartingNewSession() = runBlocking {
    isolated { context ->
        val id = CardRepository.save(context, FloatArray(160), "第九轮", conversationHistory = history(8).toString())!!
        CardRepository.update(context, id) { it.put("aiState", "needs_confirmation") }
        val record = CardRepository.get(context, id)!!
        val draft = RecordingDraft.begin(context, record)
        val session = ConversationCoordinator.confirmationSession
        try {
            ConversationCoordinator.appendConversation(context, id, record.revision, draft.id, FloatArray(160), "第十轮")
            assertEquals(id, draft.save(context, FloatArray(160), "第十轮"))
            assertEquals(session, ConversationCoordinator.confirmationSession)
            assertEquals(1, CardRepository.list(context).size)
            assertEquals(10, ConversationLimit.turns(RecordStorage.metadata(context, id)!!))
        } finally {
            draft.discard()
            RecordingDraft.release(draft.id)
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("recover-recording-${draft.id}")
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("analyze-$id")
        }
    }
}

}
