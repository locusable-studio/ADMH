package com.locusable.cuip

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.cuip.agent.HarnessCall
import com.locusable.cuip.agent.RunState
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.harness.NoteWorkspace
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.data.RecordStorage
import com.locusable.cuip.data.harness.HarnessResult
import com.locusable.cuip.data.harness.HarnessRun
import com.locusable.cuip.data.harness.HarnessStore
import com.locusable.cuip.domain.card.CardRecord
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NoteHarnessStorageTest {
    private suspend fun isolated(block: suspend (Context, CardRecord, HarnessRun, NoteWorkspace) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(app.cacheDir, "harness-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
            override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        }
        try {
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "记录项目情况，随后整理", harness = true))
            val source = checkNotNull(CardRepository.get(context, id))
            block(context, source, HarnessStore.attach(context, source), NoteWorkspace(context))
        } finally { directory.deleteRecursively() }
    }

    private suspend fun call(context: Context, run: HarnessRun, name: String, args: JSONObject): HarnessCall {
        val call = HarnessCall(UUID.randomUUID().toString(), name, args)
        HarnessStore.accept(context, run, JSONObject().put("calls", JSONArray().put(call.toJson())).put("items", JSONArray().put(
            JSONObject().put("type", "function_call").put("call_id", call.id).put("name", name).put("arguments", args.toString()))))
        return call
    }

    private suspend fun create(context: Context, run: HarnessRun, workspace: NoteWorkspace, content: String, key: String = UUID.randomUUID().toString()): Pair<String, String> {
        val args = JSONObject().put("key", key).put("changes", JSONArray().put(JSONObject().put("operation", "create").put("content", content)))
        val call = call(context, run, "apply_changes", args)
        val result = HarnessStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
        return result.output.getJSONArray("notes").getJSONObject(0).getString("id") to result.output.getString("change_id")
    }

    private suspend fun read(context: Context, run: HarnessRun, workspace: NoteWorkspace, id: String, offset: Int = 0): JSONObject {
        val call = call(context, run, "read_note", JSONObject().put("id", id).put("offset", offset))
        return HarnessStore.execute(context, run, call) { db, active -> workspace.read(db, active, call.arguments) }.output
    }

    private suspend fun edit(context: Context, run: HarnessRun, workspace: NoteWorkspace, id: String, content: String): String {
        val note = read(context, run, workspace, id)
        val args = JSONObject().put("key", UUID.randomUUID().toString()).put("changes", JSONArray().put(JSONObject()
            .put("operation", "edit").put("id", id).put("revision", note.getInt("revision")).put("content", content)))
        val call = call(context, run, "apply_changes", args)
        return HarnessStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }.output.getString("change_id")
    }

    @Test fun notesHaveIndependentIdentityAndOneTaskCanKeepEditing() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "原始内容")
            assertNotEquals(source.id, id)
            edit(context, run, workspace, id, "整理后的内容")
            edit(context, run, workspace, id, "再次补充后的内容")
            val finish = call(context, run, "finish", JSONObject().put("message", "整理完成"))
            HarnessStore.execute(context, run, finish) { _, _ -> HarnessResult(JSONObject().put("status", "completed"), RunState.COMPLETED, "整理完成") }
            val records = CardRepository.list(context)
            assertEquals(1, records.size)
            assertEquals("再次补充后的内容", records.single().text)
            assertEquals(id, records.single().sourceId)
            val events = HarnessStore.locked(context) { db -> HarnessStore.eventsLocked(db, run.sessionId) }
            assertTrue(events.toString().contains("整理完成"))
        }
    }

    @Test fun pendingCallIsDurableAndWriteAndReceiptRollBackTogether() = runBlocking {
        isolated { context, _, run, workspace ->
            val args = JSONObject().put("key", "one-create").put("changes", JSONArray().put(JSONObject().put("operation", "create").put("content", "不能重复")))
            val call = call(context, run, "apply_changes", args)
            val restored = checkNotNull(HarnessStore.pending(context, run))
            assertEquals(call.id, restored.id)
            assertTrue(runCatching {
                HarnessStore.execute(context, run, call) { db, active ->
                    workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap()))
                    throw IOException("simulate crash before receipt")
                }
            }.isFailure)
            assertEquals(0, CardRepository.list(context).count { it.intakeComplete })
            val first = HarnessStore.execute(context, run, restored) { db, active -> workspace.apply(db, active, restored, workspace.plan(db, active, restored, emptyMap())) }
            val replay = HarnessStore.execute(context, run, restored) { _, _ -> error("completed call must not execute twice") }
            assertEquals(first.output.getString("change_id"), replay.output.getString("change_id"))
            assertEquals(1, CardRepository.list(context).count { it.intakeComplete })
        }
    }

    @Test fun stableOperationKeyPreventsASecondCreationWithANewCallId() = runBlocking {
        isolated { context, _, run, workspace ->
            create(context, run, workspace, "同一任务", "stable-key")
            val args = JSONObject().put("key", "stable-key").put("changes", JSONArray().put(JSONObject().put("operation", "create").put("content", "同一任务")))
            val call = call(context, run, "apply_changes", args)
            val result = HarnessStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            assertEquals("already_applied", result.output.getString("status"))
            assertEquals(1, CardRepository.list(context).count { it.intakeComplete })
        }
    }

    @Test fun undoRestoresContentButNeverOverwritesLaterChanges() = runBlocking {
        isolated { context, _, run, workspace ->
            val (id, _) = create(context, run, workspace, "第一版")
            val change = edit(context, run, workspace, id, "第二版")
            val undo = call(context, run, "undo_changes", JSONObject().put("change_id", change))
            HarnessStore.execute(context, run, undo) { db, active -> workspace.apply(db, active, undo, workspace.undoPlan(db, active, change)) }
            assertEquals("第一版", CardRepository.get(context, id)?.text)
            val old = edit(context, run, workspace, id, "第三版")
            edit(context, run, workspace, id, "用户后来修改")
            assertTrue(runCatching { HarnessStore.locked(context) { db -> workspace.undoPlan(db, run, old) } }.isFailure)
            assertEquals("用户后来修改", CardRepository.get(context, id)?.text)
        }
    }

    @Test fun fullReplacementRequiresReadingEveryPartOfALongNote() = runBlocking {
        isolated { context, _, run, workspace ->
            val (id, _) = create(context, run, workspace, "长笔记".repeat(5000))
            val note = read(context, run, workspace, id)
            val args = JSONObject().put("key", "rewrite").put("changes", JSONArray().put(JSONObject().put("operation", "edit")
                .put("id", id).put("revision", note.getInt("revision")).put("content", "完整整理")))
            val call = call(context, run, "apply_changes", args)
            assertTrue(runCatching { HarnessStore.locked(context) { db -> workspace.plan(db, run, call, emptyMap()) } }.isFailure)
            read(context, run, workspace, id, 6000)
            read(context, run, workspace, id, 12_000)
            HarnessStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            assertEquals("完整整理", CardRepository.get(context, id)?.text)
        }
    }

    @Test fun bulkEditWaitsForAuthorizationAndRechecksAllVersions() = runBlocking {
        isolated { context, source, run, workspace ->
            val (first, _) = create(context, run, workspace, "甲")
            val (second, _) = create(context, run, workspace, "乙")
            val changes = JSONArray()
            for (id in listOf(first, second)) {
                val note = read(context, run, workspace, id)
                changes.put(JSONObject().put("operation", "edit").put("id", id).put("revision", note.getInt("revision")).put("content", "归纳"))
            }
            val call = call(context, run, "apply_changes", JSONObject().put("key", "bulk").put("changes", changes))
            val result = HarnessStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            assertEquals(RunState.WAITING_USER, result.state)
            assertEquals("甲", CardRepository.get(context, first)?.text)
            assertEquals("乙", CardRepository.get(context, second)?.text)
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision, turnId, floatArrayOf(0f), "确认执行")
            val resumed = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            val proposal = checkNotNull(resumed.proposal)
            CardRepository.update(context, second) { it.put("text", "外部更新").put("noteText", "外部更新") }
            val approval = call(context, resumed, "authorized_changes", JSONObject())
            assertTrue(runCatching {
                HarnessStore.execute(context, resumed, approval) { db, active -> workspace.apply(db, active, approval, proposal.getJSONObject("plan"), approved = true) }
            }.isFailure)
            assertEquals("甲", CardRepository.get(context, first)?.text)
            assertEquals("外部更新", CardRepository.get(context, second)?.text)
        }
    }

    @Test fun clarificationCanContinuePastTenTurnsAndKeepsItsJournal() = runBlocking {
        isolated { context, source, initial, _ ->
            var run = initial
            repeat(12) { index ->
                val question = call(context, run, "ask_user", JSONObject().put("question", "补充$index"))
                HarnessStore.execute(context, run, question) { _, _ -> HarnessResult(JSONObject().put("status", "awaiting_user"), RunState.WAITING_USER, "补充$index") }
                val waiting = checkNotNull(CardRepository.get(context, source.id))
                ConversationCoordinator.appendConversation(context, source.id, waiting.revision, "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "回答$index")
                run = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
                assertEquals(initial.sessionId, run.sessionId)
            }
            assertEquals(13, run.inputCount)
            val restored = HarnessStore.locked(context) { db -> checkNotNull(HarnessStore.findLocked(db, source.id)) }
            assertEquals(run.id, restored.id)
            assertTrue(HarnessStore.context(context, restored).toString().contains("回答11"))
        }
    }

    @Test fun closingSessionImmediatelyPreventsOutstandingWrites() = runBlocking {
        isolated { context, _, run, workspace ->
            val call = call(context, run, "apply_changes", JSONObject().put("key", "stale").put("changes", JSONArray()
                .put(JSONObject().put("operation", "create").put("content", "不应写入"))))
            HarnessStore.markClosed(context)
            val error = runCatching {
                HarnessStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertFalse(CardRepository.list(context).any { it.text == "不应写入" })
        }
    }

    @Test fun cancellingTaskPreservesSavedNotesAndRejectsOutstandingCalls() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "已经保存的内容")
            val queued = call(context, run, "read_note", JSONObject().put("id", id))
            HarnessStore.cancel(context, source)
            assertEquals("已经保存的内容", CardRepository.get(context, id)?.text)
            assertTrue(runCatching { HarnessStore.execute(context, run, queued) { db, active -> workspace.read(db, active, queued.arguments) } }
                .exceptionOrNull() is CancellationException)
            val messages = ConversationCoordinator.harnessMessages(context)
            assertTrue(messages.last().text.contains("已取消"))
            assertEquals(id, messages.last().references.single().id)
        }
    }

    @Test fun cancellingBeforeWorkerStartsStillJournalsTheConversation() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(app.cacheDir, "cancel-before-worker-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) { override fun getFilesDir() = directory }
        try {
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "暂时取消这次整理", harness = true))
            HarnessStore.cancel(context, checkNotNull(CardRepository.get(context, id)))
            val messages = ConversationCoordinator.harnessMessages(context)
            assertEquals("暂时取消这次整理", messages.first().text)
            assertTrue(messages.last().text.contains("已取消"))
            assertTrue(CardRepository.list(context).isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun staleCancelDoesNotStopANewerUserInput() = runBlocking {
        isolated { context, source, _, _ ->
            val interrupted = checkNotNull(HarnessStore.interruptForInput(context, source))
            ConversationCoordinator.appendConversation(context, source.id, interrupted.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "补充新的要求")
            assertFalse(HarnessStore.cancel(context, source))
            val current = checkNotNull(CardRepository.get(context, source.id))
            assertFalse(current.archived)
            assertEquals("pending", current.aiState)
        }
    }

    @Test fun noteReferencesSurviveContinuationAndDoNotLeakIntoTheNextTask() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "独立笔记")
            HarnessStore.pause(context, run, "等待补充")
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "继续")
            val resumed = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            val finish = call(context, resumed, "finish", JSONObject().put("message", "完成"))
            HarnessStore.execute(context, resumed, finish) { _, _ -> HarnessResult(JSONObject(), RunState.COMPLETED, "完成") }
            assertEquals(id, ConversationCoordinator.harnessMessages(context).last().references.single().id)
            val nextId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "另一个问题", harness = true))
            val next = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, nextId)))
            HarnessStore.pause(context, next, "请补充")
            assertTrue(ConversationCoordinator.harnessMessages(context).last().references.isEmpty())
        }
    }

    @Test fun emptyInterruptionPreservesThePendingCallButNewInputSupersedesIt() = runBlocking {
        isolated { context, source, run, _ ->
            val queued = call(context, run, "read_note", JSONObject().put("id", "pending"))
            val interrupted = checkNotNull(HarnessStore.interruptForInput(context, source))
            assertTrue(HarnessStore.resumeInterruptedInput(context, source.id, interrupted.revision))
            val resumed = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            assertEquals(queued.id, HarnessStore.pending(context, resumed)?.id)
            val interruptedAgain = checkNotNull(HarnessStore.interruptForInput(context, checkNotNull(CardRepository.get(context, source.id))))
            ConversationCoordinator.appendConversation(context, source.id, interruptedAgain.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "改为检索另一项")
            val corrected = HarnessStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            assertNull(HarnessStore.pending(context, corrected))
            assertTrue(HarnessStore.context(context, corrected).toString().contains("superseded"))
        }
    }

    @Test fun partialEditsRequireObservedTextAndTrackOffsetsAcrossEdits() = runBlocking {
        isolated { context, _, run, workspace ->
            val (id, _) = create(context, run, workspace, "甲乙丙丁未读内容")
            val readCall = call(context, run, "read_note", JSONObject().put("id", id).put("limit", 4))
            val note = HarnessStore.execute(context, run, readCall) { db, active -> workspace.read(db, active, readCall.arguments) }.output
            suspend fun patch(key: String, edits: JSONArray): HarnessCall = call(context, run, "apply_changes",
                JSONObject().put("key", key).put("changes", JSONArray().put(JSONObject().put("operation", "edit")
                    .put("id", id).put("revision", note.getInt("revision")).put("edits", edits))))
            val unseen = patch("unseen", JSONArray().put(JSONObject().put("before", "未读内容").put("after", "不能改")))
            assertTrue(runCatching { HarnessStore.locked(context) { db -> workspace.plan(db, run, unseen, emptyMap()) } }.isFailure)
            val seen = patch("seen", JSONArray().put(JSONObject().put("before", "甲").put("after", "一二三四五六"))
                .put(JSONObject().put("before", "丙丁").put("after", "已整理")))
            HarnessStore.execute(context, run, seen) { db, active -> workspace.apply(db, active, seen, workspace.plan(db, active, seen, emptyMap())) }
            assertEquals("一二三四五六乙已整理未读内容", CardRepository.get(context, id)?.text)
        }
    }

    @Test fun journaledAuthorizationResumesWithoutAskingTheModelForAnotherDecision() = runBlocking {
        isolated { context, source, run, workspace ->
            val ids = listOf(create(context, run, workspace, "甲").first, create(context, run, workspace, "乙").first)
            val changes = JSONArray()
            for (id in ids) {
                val note = read(context, run, workspace, id)
                changes.put(JSONObject().put("operation", "archive").put("id", id).put("revision", note.getInt("revision")))
            }
            val proposalCall = call(context, run, "apply_changes", JSONObject().put("key", "bulk").put("changes", changes))
            HarnessStore.execute(context, run, proposalCall) { db, active -> workspace.apply(db, active, proposalCall, workspace.plan(db, active, proposalCall, emptyMap())) }
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "确认归档")
            val input = checkNotNull(CardRepository.get(context, source.id))
            val resumed = HarnessStore.attach(context, input)
            call(context, resumed, "authorized_changes", JSONObject().put("outcome", "APPROVE"))
            var requests = 0
            val result = com.locusable.cuip.application.harness.NoteHarnessRunner(context, input,
                com.locusable.cuip.ai.AiConfig("https://example.test/v1", "test", "scripted", true), ready = { true }, request = { _, _, request ->
                    requests++
                    assertFalse(request.getString("instructions").startsWith("理解用户对当前待授权"))
                    JSONObject().put("status", "completed").put("output", JSONArray().put(JSONObject().put("type", "function_call")
                        .put("call_id", "finish").put("name", "finish").put("arguments", "{\"message\":\"完成\"}"))).toString()
                }).run()
            assertEquals(RunState.COMPLETED, result)
            assertEquals(1, requests)
            assertTrue(ids.all { CardRepository.get(context, it)?.archived == true })
        }
    }

    @Test fun closingConfirmationUiDoesNotArchiveAHarnessTask() = runBlocking {
        isolated { context, source, run, workspace ->
            val ids = listOf(create(context, run, workspace, "甲").first, create(context, run, workspace, "乙").first)
            val changes = JSONArray()
            for (id in ids) changes.put(JSONObject().put("operation", "archive").put("id", id)
                .put("revision", read(context, run, workspace, id).getInt("revision")))
            val proposal = call(context, run, "apply_changes", JSONObject().put("key", "bulk").put("changes", changes))
            HarnessStore.execute(context, run, proposal) { db, active -> workspace.apply(db, active, proposal, workspace.plan(db, active, proposal, emptyMap())) }
            ConversationCoordinator.endConfirmationSession()
            ConversationCoordinator.discardClosedConfirmations(context)
            assertFalse(checkNotNull(CardRepository.get(context, source.id)).archived)
            assertEquals(RunState.WAITING_USER, HarnessStore.locked(context) { db -> HarnessStore.findLocked(db, source.id)?.state })
            assertTrue(ids.all { CardRepository.get(context, it)?.archived == false })
        }
    }
}
