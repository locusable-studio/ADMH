package com.locusable.cuip

import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.cuip.ai.*
import com.locusable.cuip.data.RecordingStore
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardOperationTest {
    @Test fun closedAuthorizationRejectsLateReplyAndDelayedManualRequest() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "closed-auth-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targets = (1..2).map {
                val id = RecordingStore.save(context, floatArrayOf(0f), "记录$it")!!
                RecordingStore.update(context, id) { it.put("aiState", "ready") }
                RecordingStore.get(context, id)!!
            }
            val session = RecordingStore.confirmationSessions.value
            RecordingStore.requestArchive(context, targets)
            val pending = RecordingStore.conversation(context)!!
            RecordingStore.endConfirmationSession()
            assertNotEquals(session, RecordingStore.confirmationSessions.value)
            RecordingStore.discardClosedConfirmations(context)
            assertNull(RecordingStore.conversation(context))
            assertNull(RecordingStore.appendConversation(context, pending.id, pending.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0f), "确认"))
            RecordingStore.requestArchive(context, targets, session)
            assertNull(RecordingStore.conversation(context))
            assertTrue(targets.all { !RecordingStore.get(context, it.id)!!.archived })
        } finally { folder.deleteRecursively() }
    }

    @Test fun manualBatchUsesOneVoiceConfirmationAndExpires() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "manual-confirm-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targets = (1..14).map { index ->
                val id = RecordingStore.save(context, floatArrayOf(0f), "记录$index")!!
                RecordingStore.update(context, id) { it.put("aiState", "ready") }
                RecordingStore.get(context, id)!!
            }
            RecordingStore.requestArchive(context, targets)
            val waiting = RecordingStore.conversation(context)!!
            assertEquals("needs_confirmation", waiting.aiState)
            assertTrue(targets.all { !RecordingStore.get(context, it.id)!!.archived })
            RecordingStore.update(context, waiting.id) { it.getJSONObject("operationConfirmation").put("expiresAt", 0L) }
            RecordingStore.discardClosedConfirmations(context)
            assertNull(RecordingStore.conversation(context))
            assertTrue(targets.all { !RecordingStore.get(context, it.id)!!.archived })
            RecordingStore.requestArchive(context, targets)
            val pending = RecordingStore.conversation(context)!!
            RecordingStore.appendConversation(context, pending.id, pending.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0f), "confirm")
            assertTrue(RecordingStore.commitIntake(context, RecordingStore.get(context, pending.id)!!,
                RecordingStore.confirmedOperations(context, pending.id)!!))
            assertTrue(targets.all { RecordingStore.get(context, it.id)!!.archived })
            assertTrue(runCatching { RecordingStore.requestArchive(context, targets) }.isFailure)
            assertNull(RecordingStore.conversation(context))
        } finally { folder.deleteRecursively() }
    }

    @Test fun newestConfirmationRevokesPreviousApproval() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "confirmations-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            val targetId = RecordingStore.save(context, floatArrayOf(0.1f), "交房租")!!
            RecordingStore.update(context, targetId) {
                it.put("aiState", "ready").put("category", "todo").put("reminderText", "交房租")
                    .put("reminderState", "scheduled").put("reminderAt", System.currentTimeMillis() + 172800000)
            }
            val target = RecordingStore.get(context, targetId)!!
            suspend fun propose(): String {
                val id = RecordingStore.save(context, floatArrayOf(0.1f), "归档交房租")!!
                RecordingStore.update(context, id) { it.put("aiState", "pending") }
                val record = RecordingStore.get(context, id)!!
                val draft = JSONObject().put("text", record.text).put("sourceStart", 0).put("sourceEnd", record.text.length)
                    .put("category", "note").put("operation", "archive").put("patch", JSONObject())
                    .put("memoryReference", JSONObject().put("id", target.id).put("revision", target.revision))
                assertTrue(RecordingStore.commitIntake(context, record, listOf(draft)))
                return id
            }
            val first = propose()
            val waiting = RecordingStore.get(context, first)!!
            RecordingStore.appendConversation(context, first, waiting.revision,
                "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}", floatArrayOf(0.1f), "确认执行")
            val approvedRecord = RecordingStore.get(context, first)!!
            val approvedDrafts = RecordingStore.confirmedOperations(context, first)!!
            val second = propose()
            assertTrue(RecordingStore.get(context, first)!!.archived)
            assertNull(RecordingStore.confirmedOperations(context, first))
            assertFalse(RecordingStore.commitIntake(context, approvedRecord, approvedDrafts))
            assertFalse(RecordingStore.get(context, targetId)!!.archived)
            assertEquals(listOf(second), RecordingStore.list(context).filter { !it.archived && !it.intakeComplete }.map { it.id })
        } finally { folder.deleteRecursively() }
    }

    @Test fun voiceOperationsCommitAndCannotReplay() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = java.nio.file.Files.createTempDirectory(base.cacheDir.toPath(), "operations-").toFile()
        val context = object : ContextWrapper(base) { override fun getFilesDir() = folder }
        try {
            for (operation in listOf("update", "complete", "archive")) {
                val targetId = RecordingStore.save(context, floatArrayOf(0.1f), "交房租")!!
                RecordingStore.update(context, targetId) {
                    it.put("aiState", "ready").put("category", "todo").put("reminderText", "交房租")
                        .put("reminderState", if (operation == "update") "needs_time" else "scheduled")
                        .put("reminderAt", System.currentTimeMillis() + 172800000)
                }
                val target = RecordingStore.get(context, targetId)!!
                val source = "处理刚才那条"
                val commandId = RecordingStore.save(context, floatArrayOf(0.1f), source)!!
                RecordingStore.update(context, commandId) { it.put("aiState", "pending") }
                val pending = RecordingStore.get(context, commandId)!!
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
                assertTrue(RecordingStore.commitIntake(context, pending, drafts))
                assertFalse(RecordingStore.commitIntake(context, pending, drafts))
                if (operation != "update") {
                    assertFalse(RecordingStore.get(context, targetId)!!.archived)
                    val waiting = RecordingStore.get(context, commandId)!!
                    assertEquals("needs_confirmation", waiting.aiState)
                    assertNull(RecordingStore.confirmedOperations(context, commandId))
                    if (operation == "archive") {
                        RecordingStore.endConfirmationSession()
                        RecordingStore.discardClosedConfirmations(context)
                        assertNull(RecordingStore.confirmedOperations(context, commandId))
                        assertTrue(RecordingStore.get(context, commandId)!!.archived)
                        assertFalse(RecordingStore.get(context, targetId)!!.archived)
                        assertFalse(RecordingStore.commitIntake(context, pending, drafts))
                        continue
                    }
                    val turnId = "${System.currentTimeMillis()}-${java.util.UUID.randomUUID()}"
                    RecordingStore.appendConversation(context, commandId, waiting.revision, turnId, floatArrayOf(0.1f), "确认执行")
                    val confirmed = RecordingStore.get(context, commandId)!!
                    val approved = RecordingStore.confirmedOperations(context, commandId)!!
                    assertTrue(RecordingStore.commitIntake(context, confirmed, approved))
                    assertNull(RecordingStore.confirmedOperations(context, commandId))
                }
                val updated = RecordingStore.get(context, targetId)!!
                assertEquals(target.revision + 1, updated.revision)
                if (operation == "update") assertEquals(date, updated.reminderAt)
                else assertTrue(updated.archived)
                if (operation == "complete") assertEquals("completed", updated.reminderState)
                assertTrue(RecordingStore.get(context, commandId)!!.archived)
            }
        } finally { folder.deleteRecursively() }
    }
}
