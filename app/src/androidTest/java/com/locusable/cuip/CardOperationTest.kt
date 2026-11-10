package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.agent.IntakeAgent
import com.locusable.cuip.agent.IntakeVerdict
import com.locusable.cuip.ai.*
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.intake.IntakeCommitter
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.domain.memory.CardMemory
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardOperationTest {
    @Test fun voiceWordsDoNotAuthorizeUntilModelDecisionAndStaleDecisionsAreRejected() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "semantic-authorization-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targets = (1..2).map {
                val id = CardRepository.save(context, floatArrayOf(0f), "笔记$it")!!
                CardRepository.update(context, id) { root -> root.put("aiState", "ready") }
                CardRepository.get(context, id)!!
            }
            IntakeCommitter.requestArchive(context, targets)
            val pending = ConversationCoordinator.conversation(context)!!
            ConversationCoordinator.appendConversation(context, pending.id, pending.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0f), "确认")
            val current = CardRepository.get(context, pending.id)!!
            assertNull(ConversationCoordinator.confirmedOperations(context, pending.id))
            val proposal = ConversationCoordinator.pendingAuthorization(context, current)!!
            val messages = ConversationCoordinator.modelMessages(context, current)
            val request = AuthorizationReviewProtocol.request(AiConfig(), proposal, messages)
            assertTrue(request.getString("state").contains("确认"))
            assertTrue(request.getString("state").contains(targets.first().id))
            val revise = AuthorizationReviewProtocol.parse("""{"answers":{"authorization":{"type":"choice","choice":"revise"}}}""")
            assertEquals(com.locusable.cuip.domain.authorization.AuthorizationOutcome.REVISE, revise)
            ConversationCoordinator.resolveAuthorization(context, current, false)
            assertNull(ConversationCoordinator.confirmedOperations(context, pending.id))
            assertTrue(targets.none { CardRepository.get(context, it.id)!!.archived })
            assertTrue(runCatching { ConversationCoordinator.resolveAuthorization(context, current, true) }.isFailure)
            IntakeCommitter.requestArchive(context, targets)
            val next = ConversationCoordinator.conversation(context)!!
            ConversationCoordinator.appendConversation(context, next.id, next.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0f), "按你列出的那样办")
            val waiting = CardRepository.get(context, next.id)!!
            ConversationCoordinator.endConfirmationSession()
            assertTrue(runCatching { ConversationCoordinator.resolveAuthorization(context, waiting, true) }.isFailure)
            assertTrue(targets.none { CardRepository.get(context, it.id)!!.archived })
        } finally { folder.deleteRecursively() }
    }

    @Test fun closedAuthorizationRejectsLateReplyAndDelayedManualRequest() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "closed-auth-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targets = (1..2).map {
                val id = CardRepository.save(context, floatArrayOf(0f), "记录$it")!!
                CardRepository.update(context, id) { it.put("aiState", "ready") }
                CardRepository.get(context, id)!!
            }
            val session = ConversationCoordinator.confirmationSessions.value
            IntakeCommitter.requestArchive(context, targets)
            val pending = ConversationCoordinator.conversation(context)!!
            ConversationCoordinator.endConfirmationSession()
            assertNotEquals(session, ConversationCoordinator.confirmationSessions.value)
            ConversationCoordinator.discardClosedConfirmations(context)
            assertNull(ConversationCoordinator.conversation(context))
            assertNull(ConversationCoordinator.appendConversation(context, pending.id, pending.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0f), "确认"))
            IntakeCommitter.requestArchive(context, targets, session)
            assertNull(ConversationCoordinator.conversation(context))
            assertTrue(targets.all { !CardRepository.get(context, it.id)!!.archived })
        } finally { folder.deleteRecursively() }
    }

    @Test fun manualBatchUsesOneVoiceConfirmationAndExpires() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "manual-confirm-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targets = (1..14).map { index ->
                val id = CardRepository.save(context, floatArrayOf(0f), "记录$index")!!
                CardRepository.update(context, id) { it.put("aiState", "ready") }
                CardRepository.get(context, id)!!
            }
            IntakeCommitter.requestArchive(context, targets)
            val waiting = ConversationCoordinator.conversation(context)!!
            assertEquals("needs_confirmation", waiting.aiState)
            assertTrue(targets.all { !CardRepository.get(context, it.id)!!.archived })
            CardRepository.update(context, waiting.id) { it.getJSONObject("operationConfirmation").put("expiresAt", 0L) }
            ConversationCoordinator.discardClosedConfirmations(context)
            assertNull(ConversationCoordinator.conversation(context))
            assertTrue(targets.all { !CardRepository.get(context, it.id)!!.archived })
            IntakeCommitter.requestArchive(context, targets)
            val pending = ConversationCoordinator.conversation(context)!!
            ConversationCoordinator.appendConversation(context, pending.id, pending.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0f), "confirm")
            assertNull(ConversationCoordinator.confirmedOperations(context, pending.id))
            ConversationCoordinator.resolveAuthorization(context, CardRepository.get(context, pending.id)!!, true)
            assertTrue(IntakeCommitter.commitIntake(context, CardRepository.get(context, pending.id)!!,
                ConversationCoordinator.confirmedOperations(context, pending.id)!!))
            assertTrue(targets.all { CardRepository.get(context, it.id)!!.archived })
            assertTrue(runCatching { IntakeCommitter.requestArchive(context, targets) }.isFailure)
            assertNull(ConversationCoordinator.conversation(context))
        } finally { folder.deleteRecursively() }
    }

    @Test fun newestConfirmationRevokesPreviousApproval() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "confirmations-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targetId = CardRepository.save(context, floatArrayOf(0.1f), "交房租")!!
            CardRepository.update(context, targetId) {
                it.put("aiState", "ready").put("category", "todo").put("reminderText", "交房租")
                    .put("reminderState", "scheduled").put("reminderAt", System.currentTimeMillis() + 172800000)
            }
            val target = CardRepository.get(context, targetId)!!
            suspend fun propose(): String {
                val id = CardRepository.save(context, floatArrayOf(0.1f), "归档交房租")!!
                CardRepository.update(context, id) { it.put("aiState", "pending") }
                val record = CardRepository.get(context, id)!!
                val draft = JSONObject().put("text", record.text).put("sourceStart", 0).put("sourceEnd", record.text.length)
                    .put("category", "note").put("operation", "archive").put("patch", JSONObject())
                    .put("memoryReference", JSONObject().put("id", target.id).put("revision", target.revision))
                assertTrue(IntakeCommitter.commitIntake(context, record, listOf(draft)))
                return id
            }
            val first = propose()
            val waiting = CardRepository.get(context, first)!!
            ConversationCoordinator.appendConversation(context, first, waiting.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0.1f), "确认执行")
            val approvedRecord = ConversationCoordinator.resolveAuthorization(context, CardRepository.get(context, first)!!, true)
            val approvedDrafts = ConversationCoordinator.confirmedOperations(context, first)!!
            val second = propose()
            assertTrue(CardRepository.get(context, first)!!.archived)
            assertNull(ConversationCoordinator.confirmedOperations(context, first))
            assertFalse(IntakeCommitter.commitIntake(context, approvedRecord, approvedDrafts))
            assertFalse(CardRepository.get(context, targetId)!!.archived)
            assertEquals(listOf(second), CardRepository.list(context).filter { !it.archived && !it.intakeComplete }.map { it.id })
        } finally { folder.deleteRecursively() }
    }

    @Test fun voiceOperationsCommitAndCannotReplay() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "operations-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            for (operation in listOf("update", "complete", "archive")) {
                val targetId = CardRepository.save(context, floatArrayOf(0.1f), "交房租")!!
                CardRepository.update(context, targetId) {
                    it.put("aiState", "ready").put("category", "todo").put("reminderText", "交房租")
                        .put("reminderState", if (operation == "update") "needs_time" else "scheduled")
                        .put("reminderAt", System.currentTimeMillis() + 172800000)
                }
                val target = CardRepository.get(context, targetId)!!
                val source = "处理刚才那条"
                val commandId = CardRepository.save(context, floatArrayOf(0.1f), source)!!
                CardRepository.update(context, commandId) { it.put("aiState", "pending") }
                val pending = CardRepository.get(context, commandId)!!
                val patch = JSONObject()
                val date = System.currentTimeMillis() + 172800000
                if (operation == "update") patch.put("reminderAt", date)
                val commands = ArrayDeque(listOf(
                    JSONObject().put("tool", "search").put("query", "").toString(),
                    JSONObject().put("tool", "stage").put("text", source).put("operation", operation)
                        .put("memoryId", targetId).put("reference", "刚才那条").put("patch", patch).toString(),
                    """{"tool":"finish"}"""
                ))
                val drafts = IntakeAgent(next = { commands.removeFirst() },
                    search = { listOf(CardMemory(targetId, target.revision, target.text, target.category, target.createdAt)) },
                    extract = { _, _ -> error("操作不能进入新增提取") },
                    review = { _, _, _ -> IntakeVerdict("complete", "none") }).run(source)
                assertTrue(IntakeCommitter.commitIntake(context, pending, drafts))
                assertFalse(IntakeCommitter.commitIntake(context, pending, drafts))
                if (operation != "update") {
                    assertFalse(CardRepository.get(context, targetId)!!.archived)
                    val waiting = CardRepository.get(context, commandId)!!
                    assertEquals("needs_confirmation", waiting.aiState)
                    assertNull(ConversationCoordinator.confirmedOperations(context, commandId))
                    if (operation == "archive") {
                        ConversationCoordinator.endConfirmationSession()
                        ConversationCoordinator.discardClosedConfirmations(context)
                        assertNull(ConversationCoordinator.confirmedOperations(context, commandId))
                        assertTrue(CardRepository.get(context, commandId)!!.archived)
                        assertFalse(CardRepository.get(context, targetId)!!.archived)
                        assertFalse(IntakeCommitter.commitIntake(context, pending, drafts))
                        continue
                    }
                    val turnId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
                    ConversationCoordinator.appendConversation(context, commandId, waiting.revision, turnId, floatArrayOf(0.1f), "是的")
                    val confirmed = ConversationCoordinator.resolveAuthorization(context, CardRepository.get(context, commandId)!!, true)
                    val approved = ConversationCoordinator.confirmedOperations(context, commandId)!!
                    assertTrue(IntakeCommitter.commitIntake(context, confirmed, approved))
                    assertNull(ConversationCoordinator.confirmedOperations(context, commandId))
                }
                val updated = CardRepository.get(context, targetId)!!
                assertEquals(target.revision + 1, updated.revision)
                if (operation == "update") assertEquals(date, updated.reminderAt)
                else assertTrue(updated.archived)
                if (operation == "complete") assertEquals("completed", updated.reminderState)
                assertTrue(CardRepository.get(context, commandId)!!.archived)
            }
        } finally { folder.deleteRecursively() }
    }
}
