package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import com.locusable.admh.agent.RunState
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.application.card.CardWorkspace
import com.locusable.admh.application.conversation.ConversationCoordinator
import com.locusable.admh.application.conversation.ChatAgent
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.domain.conversation.ClarificationAnswer
import com.locusable.admh.data.CardRepository
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.memory.MemoryTopics
import com.locusable.admh.application.memory.MemoryTopicTools
import com.locusable.admh.data.memory.TopicChanges
import com.locusable.admh.data.session.AgentRun
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.session.ToolResult
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.memory.MemorySegment
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SessionStorageTest {
    private suspend fun isolated(block: suspend (Context, CardRecord, AgentRun, CardWorkspace) -> Unit) {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(app.cacheDir, "harness-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(app) {
            override fun getFilesDir() = directory
            override fun getNoBackupFilesDir() = File(directory, "no-backup").apply { mkdirs() }
        }
        try {
            val id = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "记录项目情况，随后整理", harness = true))
            val source = checkNotNull(CardRepository.get(context, id))
            block(context, source, SessionStore.attach(context, source), CardWorkspace(context))
        } finally { directory.deleteRecursively() }
    }

    private suspend fun call(context: Context, run: AgentRun, name: String, args: JSONObject): ToolCall {
        val call = ToolCall(UUID.randomUUID().toString(), name, args)
        SessionStore.accept(context, run, JSONObject().put("calls", JSONArray().put(call.toJson())).put("items", JSONArray().put(
            JSONObject().put("type", "function_call").put("call_id", call.id).put("name", name).put("arguments", args.toString()))))
        return call
    }

    private suspend fun create(context: Context, run: AgentRun, workspace: CardWorkspace, content: String, key: String = UUID.randomUUID().toString()): Pair<String, String> {
        val args = JSONObject().put("key", key).put("changes", JSONArray().put(JSONObject().put("operation", "create").put("content", content)))
        val call = call(context, run, "apply_changes", args)
        val result = SessionStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
        return result.output.getJSONArray("notes").getJSONObject(0).getString("id") to result.output.getString("change_id")
    }

    private suspend fun read(context: Context, run: AgentRun, workspace: CardWorkspace, id: String, offset: Int = 0): JSONObject {
        val call = call(context, run, "read_note", JSONObject().put("id", id).put("offset", offset))
        return SessionStore.execute(context, run, call) { db, active -> workspace.read(db, active, call.arguments) }.output
    }

    private suspend fun edit(context: Context, run: AgentRun, workspace: CardWorkspace, id: String, content: String): String {
        val note = read(context, run, workspace, id)
        val args = JSONObject().put("key", UUID.randomUUID().toString()).put("changes", JSONArray().put(JSONObject()
            .put("operation", "edit").put("id", id).put("revision", note.getInt("revision")).put("content", content)))
        val call = call(context, run, "apply_changes", args)
        return SessionStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }.output.getString("change_id")
    }

    @Test fun notesHaveIndependentIdentityAndOneTaskCanKeepEditing() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "原始内容")
            assertNotEquals(source.id, id)
            edit(context, run, workspace, id, "整理后的内容")
            edit(context, run, workspace, id, "再次补充后的内容")
            val finish = call(context, run, "finish", JSONObject().put("message", "整理完成"))
            SessionStore.execute(context, run, finish) { _, _ -> ToolResult(JSONObject().put("status", "completed"), RunState.COMPLETED, "整理完成") }
            val records = CardRepository.list(context)
            assertEquals(1, records.size)
            assertEquals("再次补充后的内容", records.single().text)
            assertEquals(id, records.single().sourceId)
            val events = SessionStore.locked(context) { db -> SessionStore.eventsLocked(db, run.sessionId) }
            assertTrue(events.toString().contains("整理完成"))
        }
    }

    @Test fun pendingCallIsDurableAndWriteAndReceiptRollBackTogether() = runBlocking {
        isolated { context, _, run, workspace ->
            val args = JSONObject().put("key", "one-create").put("changes", JSONArray().put(JSONObject().put("operation", "create").put("content", "不能重复")))
            val call = call(context, run, "apply_changes", args)
            val restored = checkNotNull(SessionStore.pending(context, run))
            assertEquals(call.id, restored.id)
            assertTrue(runCatching {
                SessionStore.execute(context, run, call) { db, active ->
                    workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap()))
                    throw IOException("simulate crash before receipt")
                }
            }.isFailure)
            assertEquals(0, CardRepository.list(context).count { it.intakeComplete })
            val first = SessionStore.execute(context, run, restored) { db, active -> workspace.apply(db, active, restored, workspace.plan(db, active, restored, emptyMap())) }
            val replay = SessionStore.execute(context, run, restored) { _, _ -> error("completed call must not execute twice") }
            assertEquals(first.output.getString("change_id"), replay.output.getString("change_id"))
            assertEquals(1, CardRepository.list(context).count { it.intakeComplete })
        }
    }

    @Test fun stableOperationKeyPreventsASecondCreationWithANewCallId() = runBlocking {
        isolated { context, _, run, workspace ->
            create(context, run, workspace, "同一任务", "stable-key")
            val args = JSONObject().put("key", "stable-key").put("changes", JSONArray().put(JSONObject().put("operation", "create").put("content", "同一任务")))
            val call = call(context, run, "apply_changes", args)
            val result = SessionStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            assertEquals("already_applied", result.output.getString("status"))
            assertEquals(1, CardRepository.list(context).count { it.intakeComplete })
        }
    }

    @Test fun undoRestoresContentButNeverOverwritesLaterChanges() = runBlocking {
        isolated { context, _, run, workspace ->
            val (id, _) = create(context, run, workspace, "第一版")
            val change = edit(context, run, workspace, id, "第二版")
            val undo = call(context, run, "undo_changes", JSONObject().put("change_id", change))
            SessionStore.execute(context, run, undo) { db, active -> workspace.apply(db, active, undo, workspace.undoPlan(db, active, change)) }
            assertEquals("第一版", CardRepository.get(context, id)?.text)
            val old = edit(context, run, workspace, id, "第三版")
            edit(context, run, workspace, id, "用户后来修改")
            assertTrue(runCatching { SessionStore.locked(context) { db -> workspace.undoPlan(db, run, old) } }.isFailure)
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
            assertTrue(runCatching { SessionStore.locked(context) { db -> workspace.plan(db, run, call, emptyMap()) } }.isFailure)
            read(context, run, workspace, id, 6000)
            read(context, run, workspace, id, 12_000)
            SessionStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            assertEquals("完整整理", CardRepository.get(context, id)?.text)
        }
    }

    @Test fun approvalDecisionIsBoundToTheProposalAndBypassesModelClassification() = runBlocking {
        for (approved in listOf(true, false)) isolated { context, source, run, workspace ->
            val ids = listOf("甲", "乙").map { create(context, run, workspace, it).first }
            val changes = JSONArray(ids.map { id ->
                JSONObject().put("operation", "edit").put("id", id)
                    .put("revision", read(context, run, workspace, id).getInt("revision")).put("content", "已更新")
            })
            val edit = call(context, run, "apply_changes", JSONObject().put("key", "approval-test").put("changes", changes))
            val waiting = SessionStore.execute(context, run, edit) { db, active ->
                workspace.apply(db, active, edit, workspace.plan(db, active, edit, emptyMap()))
            }
            assertEquals(RunState.WAITING_USER, waiting.state)
            assertTrue(waiting.message.isBlank())
            val record = checkNotNull(CardRepository.get(context, source.id))
            val approval = checkNotNull(ConversationCoordinator.operationApproval(context, record))
            assertEquals(2, approval.changes.size)
            assertNull(ConversationCoordinator.clarification(context, record))
            val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertNull(ConversationCoordinator.appendConversation(context, source.id, record.revision, turnId,
                floatArrayOf(0f), "执行", ClarificationAnswer("unrelated", selected = true, approve = true)))
            assertEquals(source.id, ConversationCoordinator.appendConversation(context, source.id, record.revision, turnId,
                floatArrayOf(0f), if (approved) "执行" else "取消", ClarificationAnswer(approval.id, selected = true, approve = approved)))
            val resumed = checkNotNull(CardRepository.get(context, source.id))
            var requests = 0
            val agent = ChatAgent(context, resumed, AiConfig("https://example.test/v1", "test", "scripted"),
                request = { _, _, body ->
                    requests++
                    assertFalse(body.getJSONArray("tools").toString().contains("review_authorization"))
                    assertEquals(listOf("已更新", "已更新"), ids.map { CardRepository.get(context, it)?.text })
                    chatTextResponse("已完成")
                }, ready = { true })
            assertEquals(if (approved) RunState.COMPLETED else RunState.CANCELLED, agent.run())
            assertEquals(if (approved) 1 else 0, requests)
            assertEquals(if (approved) listOf("已更新", "已更新") else listOf("甲", "乙"), ids.map { CardRepository.get(context, it)?.text })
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
            val result = SessionStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            assertEquals(RunState.WAITING_USER, result.state)
            assertEquals("甲", CardRepository.get(context, first)?.text)
            assertEquals("乙", CardRepository.get(context, second)?.text)
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision, turnId, floatArrayOf(0f), "确认执行")
            val resumed = SessionStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            val proposal = checkNotNull(resumed.proposal)
            CardRepository.update(context, second) { it.put("text", "外部更新").put("noteText", "外部更新") }
            val approval = call(context, resumed, "authorized_changes", JSONObject())
            assertTrue(runCatching {
                SessionStore.execute(context, resumed, approval) { db, active -> workspace.apply(db, active, approval, proposal.getJSONObject("plan"), approved = true) }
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
                SessionStore.execute(context, run, question) { _, _ -> ToolResult(JSONObject().put("status", "awaiting_user"), RunState.WAITING_USER, "补充$index") }
                val waiting = checkNotNull(CardRepository.get(context, source.id))
                ConversationCoordinator.appendConversation(context, source.id, waiting.revision, "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "回答$index")
                run = SessionStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
                assertEquals(initial.sessionId, run.sessionId)
            }
            assertEquals(13, run.inputCount)
            val restored = SessionStore.locked(context) { db -> checkNotNull(SessionStore.findLocked(db, source.id)) }
            assertEquals(run.id, restored.id)
            assertTrue(SessionStore.context(context, restored).toString().contains("回答11"))
        }
    }

    @Test fun closingSessionImmediatelyPreventsOutstandingWrites() = runBlocking {
        isolated { context, _, run, workspace ->
            val call = call(context, run, "apply_changes", JSONObject().put("key", "stale").put("changes", JSONArray()
                .put(JSONObject().put("operation", "create").put("content", "不应写入"))))
            SessionStore.markClosed(context)
            val error = runCatching {
                SessionStore.execute(context, run, call) { db, active -> workspace.apply(db, active, call, workspace.plan(db, active, call, emptyMap())) }
            }.exceptionOrNull()
            assertTrue(error is CancellationException)
            assertFalse(CardRepository.list(context).any { it.text == "不应写入" })
        }
    }

    @Test fun cancellingTaskPreservesSavedNotesAndRejectsOutstandingCalls() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "已经保存的内容")
            val queued = call(context, run, "read_note", JSONObject().put("id", id))
            SessionStore.cancel(context, source)
            assertEquals("已经保存的内容", CardRepository.get(context, id)?.text)
            assertTrue(runCatching { SessionStore.execute(context, run, queued) { db, active -> workspace.read(db, active, queued.arguments) } }
                .exceptionOrNull() is CancellationException)
            val messages = ConversationCoordinator.sessionMessages(context)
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
            SessionStore.cancel(context, checkNotNull(CardRepository.get(context, id)))
            val messages = ConversationCoordinator.sessionMessages(context)
            assertEquals("暂时取消这次整理", messages.first().text)
            assertTrue(messages.last().text.contains("已取消"))
            assertTrue(CardRepository.list(context).isEmpty())
        } finally { directory.deleteRecursively() }
    }

    @Test fun staleCancelDoesNotStopANewerUserInput() = runBlocking {
        isolated { context, source, _, _ ->
            val interrupted = checkNotNull(SessionStore.interruptForInput(context, source))
            ConversationCoordinator.appendConversation(context, source.id, interrupted.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "补充新的要求")
            assertFalse(SessionStore.cancel(context, source))
            val current = checkNotNull(CardRepository.get(context, source.id))
            assertFalse(current.archived)
            assertEquals("pending", current.aiState)
        }
    }

    @Test fun noteReferencesSurviveContinuationAndDoNotLeakIntoTheNextTask() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "独立笔记")
            SessionStore.pause(context, run, "等待补充")
            val waiting = checkNotNull(CardRepository.get(context, source.id))
            ConversationCoordinator.appendConversation(context, source.id, waiting.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "继续")
            val resumed = SessionStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            val finish = call(context, resumed, "finish", JSONObject().put("message", "完成"))
            SessionStore.execute(context, resumed, finish) { _, _ -> ToolResult(JSONObject(), RunState.COMPLETED, "完成") }
            assertEquals(id, ConversationCoordinator.sessionMessages(context).last().references.single().id)
            val nextId = checkNotNull(CardRepository.save(context, floatArrayOf(0f), "另一个问题", harness = true))
            val next = SessionStore.attach(context, checkNotNull(CardRepository.get(context, nextId)))
            SessionStore.pause(context, next, "请补充")
            assertTrue(ConversationCoordinator.sessionMessages(context).last().references.isEmpty())
        }
    }

    @Test fun emptyInterruptionPreservesThePendingCallButNewInputSupersedesIt() = runBlocking {
        isolated { context, source, run, _ ->
            val queued = call(context, run, "read_note", JSONObject().put("id", "pending"))
            val interrupted = checkNotNull(SessionStore.interruptForInput(context, source))
            assertTrue(SessionStore.resumeInterruptedInput(context, source.id, interrupted.revision))
            val resumed = SessionStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            assertEquals(queued.id, SessionStore.pending(context, resumed)?.id)
            val interruptedAgain = checkNotNull(SessionStore.interruptForInput(context, checkNotNull(CardRepository.get(context, source.id))))
            ConversationCoordinator.appendConversation(context, source.id, interruptedAgain.revision,
                "${System.currentTimeMillis()}-${UUID.randomUUID()}", floatArrayOf(0f), "改为检索另一项")
            val corrected = SessionStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
            assertNull(SessionStore.pending(context, corrected))
            assertTrue(SessionStore.context(context, corrected).toString().contains("superseded"))
        }
    }

    @Test fun partialEditsRequireObservedTextAndTrackOffsetsAcrossEdits() = runBlocking {
        isolated { context, _, run, workspace ->
            val (id, _) = create(context, run, workspace, "甲乙丙丁未读内容")
            val readCall = call(context, run, "read_note", JSONObject().put("id", id).put("limit", 4))
            val note = SessionStore.execute(context, run, readCall) { db, active -> workspace.read(db, active, readCall.arguments) }.output
            suspend fun patch(key: String, edits: JSONArray): ToolCall = call(context, run, "apply_changes",
                JSONObject().put("key", key).put("changes", JSONArray().put(JSONObject().put("operation", "edit")
                    .put("id", id).put("revision", note.getInt("revision")).put("edits", edits))))
            val unseen = patch("unseen", JSONArray().put(JSONObject().put("before", "未读内容").put("after", "不能改")))
            assertTrue(runCatching { SessionStore.locked(context) { db -> workspace.plan(db, run, unseen, emptyMap()) } }.isFailure)
            val seen = patch("seen", JSONArray().put(JSONObject().put("before", "甲").put("after", "一二三四五六"))
                .put(JSONObject().put("before", "丙丁").put("after", "已整理")))
            SessionStore.execute(context, run, seen) { db, active -> workspace.apply(db, active, seen, workspace.plan(db, active, seen, emptyMap())) }
            assertEquals("一二三四五六乙已整理未读内容", CardRepository.get(context, id)?.text)
        }
    }

    @Test fun timelessTodoSupportsCreateRewriteAndPartialEditWithoutLosingAlarm() = runBlocking {
        isolated { context, _, run, workspace ->
            suspend fun apply(change: JSONObject): JSONObject {
                val tool = call(context, run, "apply_changes", JSONObject().put("key", UUID.randomUUID().toString()).put("changes", JSONArray().put(change)))
                val prepared = workspace.prepare(tool, run)
                return SessionStore.execute(context, run, tool) { db, active ->
                    workspace.apply(db, active, tool, workspace.plan(db, active, tool, prepared))
                }.output
            }
            val structured = JSONObject().put("category", "todo").put("data", JSONObject()
                .put("content", "提交报告").put("due_at", JSONObject.NULL).put("needs_confirmation", true).put("time_complete", false))
            val created = apply(JSONObject().put("operation", "create").put("structured", structured))
            val id = created.getJSONArray("notes").getJSONObject(0).getString("id")
            val initial = checkNotNull(CardRepository.get(context, id))
            assertEquals("提交报告", initial.text)
            assertEquals("none", initial.reminderState)
            assertNull(initial.reminderAt)
            val oldSuggestion = 1_700_000_000_000L
            val alarm = System.currentTimeMillis() + 3_600_000
            SessionStore.locked(context) {
                val root = checkNotNull(RecordStorage.metadata(context, id))
                root.put("suggestedReminderAt", oldSuggestion).put("reminderAt", alarm).put("reminderState", "scheduled")
                RecordStorage.persist(context, id, root)
                RecordStorage.markChanged(context, id)
            }
            val read = read(context, run, workspace, id)
            val draft = read.getJSONObject("structured")
            assertTrue(draft.has("data"))
            draft.getJSONObject("data").put("content", "提交修订报告")
            apply(JSONObject().put("operation", "edit").put("id", id).put("revision", read.getInt("revision"))
                .put("content", "提交修订报告").put("structured", draft))
            val revised = checkNotNull(CardRepository.get(context, id))
            assertEquals("提交修订报告", revised.reminderText)
            assertEquals(alarm, revised.reminderAt)
            assertEquals(oldSuggestion, revised.suggestedReminderAt)
            val next = read(context, run, workspace, id)
            apply(JSONObject().put("operation", "edit").put("id", id).put("revision", next.getInt("revision"))
                .put("edits", JSONArray().put(JSONObject().put("before", "修订").put("after", "最终"))))
            val final = checkNotNull(CardRepository.get(context, id))
            assertEquals("提交最终报告", final.text)
            assertEquals(final.text, final.reminderText)
            assertEquals("scheduled", final.reminderState)
            assertEquals(alarm, final.reminderAt)
        }
    }

    @Test fun measurementAndLedgerSupportStructuredCreateAndPartialEdits() = runBlocking {
        isolated { context, _, run, workspace ->
            val (sourceId, _) = create(context, run, workspace, "体重65 kg，午餐支出30元，小王付款。")
            read(context, run, workspace, sourceId)
            val drafts = listOf(
                JSONObject().put("category", "measurement").put("data", JSONObject().put("entry",
                    JSONObject().put("metric", "体重").put("value", "65").put("unit", "kg"))),
                JSONObject().put("category", "ledger").put("data", JSONObject().put("entry",
                    JSONObject().put("amount", "30").put("amount_text", "30元").put("direction", "expense").put("currency", "CNY")
                        .put("people", JSONArray(listOf("小王"))).put("items", JSONArray(listOf("午餐"))))))
            for (draft in drafts) {
                val creation = call(context, run, "apply_changes", JSONObject().put("key", UUID.randomUUID().toString())
                    .put("changes", JSONArray().put(JSONObject().put("operation", "create").put("structured", draft).put("sources", JSONArray(listOf(sourceId))))))
                val prepared = workspace.prepare(creation, run)
                val result = SessionStore.execute(context, run, creation) { db, active ->
                    workspace.apply(db, active, creation, workspace.plan(db, active, creation, prepared))
                }
                val id = result.output.getJSONArray("notes").getJSONObject(0).getString("id")
                val original = read(context, run, workspace, id)
                val text = original.getString("content")
                val change = call(context, run, "apply_changes", JSONObject().put("key", UUID.randomUUID().toString())
                    .put("changes", JSONArray().put(JSONObject().put("operation", "edit").put("id", id).put("revision", original.getInt("revision"))
                        .put("structured", original.getJSONObject("structured"))
                        .put("edits", JSONArray().put(JSONObject().put("before", text).put("after", text + "\n已核对"))))))
                val updates = workspace.prepare(change, run)
                SessionStore.execute(context, run, change) { db, active -> workspace.apply(db, active, change, workspace.plan(db, active, change, updates)) }
                val saved = checkNotNull(CardRepository.get(context, id))
                assertEquals(draft.getString("category"), saved.category)
                assertTrue(saved.text.endsWith("已核对"))
                assertTrue(saved.measurementEntry != null || saved.ledgerEntry != null)
            }
        }
    }

    @Test fun topicEditsRequireConfirmationAndUndoPreservesOriginals() = runBlocking {
        isolated { context, source, initialRun, workspace ->
            val first = MemorySegment("first-memory", "ambient", 1_000, 2_000, "原始内容".repeat(160))
            val second = MemorySegment("second-memory", "ambient", 2_000, 3_000, "第二条内容")
            val third = MemorySegment("third-memory", "ambient", 4_000, 5_000, "第三条内容")
            MemoryStore.saveSegments(context, listOf(first, second, third))
            val topicId = "sample-topic"
            val anotherTopic = "another-topic"
            SessionStore.locked(context) { db ->
                db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed) VALUES(?,'另一个主题','',4000,5000,1,1)",
                    arrayOf(anotherTopic))
                db.execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES(?,?)", arrayOf(third.id, anotherTopic))
                db.execSQL(
                    "INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed) VALUES(?,'旧标题','摘要',1000,3000,1,1)",
                    arrayOf(topicId),
                )
                for (memory in listOf(first, second)) {
                    db.execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES(?,?)", arrayOf(memory.id, topicId))
                }
                val page = MemoryTopicTools.read(db, topicId, 0, 1)
                assertEquals(first.id, page.getJSONArray("memories").getJSONObject(0).getString("id"))
                assertTrue(page.getJSONArray("memories").getJSONObject(0).getBoolean("truncated"))
                assertTrue(page.getBoolean("has_more"))
                val last = MemoryTopicTools.read(db, topicId, page.getInt("next_offset"), 1)
                assertEquals(second.id, last.getJSONArray("memories").getJSONObject(0).getString("id"))
                assertFalse(last.getBoolean("has_more"))
            }
            var run = initialRun
            suspend fun approve(waiting: ToolResult): JSONObject {
                assertEquals(RunState.WAITING_USER, waiting.state)
                val current = checkNotNull(CardRepository.get(context, source.id))
                val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
                ConversationCoordinator.appendConversation(context, source.id, current.revision, turnId, floatArrayOf(0f), "确认执行")
                run = SessionStore.attach(context, checkNotNull(CardRepository.get(context, source.id)))
                val plan = checkNotNull(run.proposal).getJSONObject("plan")
                val approval = call(context, run, "authorized_changes", JSONObject())
                return SessionStore.execute(context, run, approval) { db, active ->
                    workspace.apply(db, active, approval, plan, approved = true)
                }.output
            }
            suspend fun propose(name: String, args: JSONObject): ToolResult {
                val action = call(context, run, name, args)
                return SessionStore.execute(context, run, action) { db, active ->
                    if (name == "undo_changes") {
                        workspace.apply(db, active, action, workspace.undoPlan(db, active, args.getString("change_id")))
                    } else workspace.changeTopic(db, active, action)
                }
            }
            suspend fun title() = SessionStore.locked(context) { MemoryTopics.topic(it, topicId)?.title }
            val rename = propose("rename_topic", JSONObject().put("key", "rename").put("id", topicId)
                .put("revision", 1).put("title", "新标题"))
            assertEquals("旧标题", title())
            val renamed = approve(rename)
            assertEquals("新标题", title())
            approve(propose("undo_changes", JSONObject().put("change_id", renamed.getString("change_id"))))
            assertEquals("旧标题", title())

            suspend fun summary() = SessionStore.locked(context) { MemoryTopics.topic(it, topicId)?.summary }
            val updateSummary = propose("update_topic_summary", JSONObject().put("key", "update-summary").put("id", topicId)
                .put("revision", 3).put("summary", "新摘要"))
            assertEquals("摘要", summary())
            assertEquals(appText(R.string.approval_update_topic_summary, "旧标题", "新摘要"),
                updateSummary.output.getJSONArray("changes").getString(0))
            val updated = approve(updateSummary)
            assertEquals("新摘要", summary())
            assertEquals("旧标题", title())
            approve(propose("undo_changes", JSONObject().put("change_id", updated.getString("change_id"))))
            assertEquals("摘要", summary())

            val dissolve = propose("dissolve_topic", JSONObject().put("key", "dissolve").put("topics", JSONArray()
                .put(JSONObject().put("id", topicId).put("revision", 5))
                .put(JSONObject().put("id", anotherTopic).put("revision", 1))))
            assertEquals(2, dissolve.output.getJSONArray("changes").length())
            assertEquals(appText(R.string.approval_dissolve_topic, "旧标题", 2), dissolve.output.getJSONArray("changes").getString(0))
            assertEquals("旧标题", title())
            val dissolved = approve(dissolve)
            assertEquals(2, dissolved.getJSONArray("topics").length())
            assertNull(title())
            SessionStore.locked(context) { db ->
                assertEquals(emptyList<String>(), MemoryTopics.sourceIds(db, topicId))
                assertEquals(first.text, MemoryStore.read(db, first.id)?.text)
                assertEquals(second.text, MemoryStore.read(db, second.id)?.text)
                db.rawQuery("SELECT count(*) FROM memory_topic_standalone", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(3, it.getInt(0))
                }
            }
            approve(propose("undo_changes", JSONObject().put("change_id", dissolved.getString("change_id"))))
            SessionStore.locked(context) { db ->
                assertEquals("旧标题", MemoryTopics.topic(db, topicId)?.title)
                assertEquals(listOf(first.id, second.id), MemoryTopics.sourceIds(db, topicId))
                assertEquals(listOf(third.id), MemoryTopics.sourceIds(db, anotherTopic))
                assertEquals(first.text, MemoryStore.read(db, first.id)?.text)
                db.rawQuery("SELECT count(*) FROM memory_topic_standalone", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals(0, it.getInt(0))
                }
            }
            val access = com.locusable.admh.data.settings.FullAccessPreferences
            access.setEnabled(context, true)
            try {
                val revision = SessionStore.locked(context) { db -> checkNotNull(MemoryTopics.topic(db, topicId)).revision }
                val direct = propose("update_topic_summary", JSONObject().put("key", "direct-summary")
                    .put("id", topicId).put("revision", revision).put("summary", "直接更新"))
                assertEquals("committed", direct.output.getString("status"))
                assertEquals(RunState.RUNNING, direct.state)
                assertEquals("直接更新", summary())
                val otherRevision = SessionStore.locked(context) { db -> checkNotNull(MemoryTopics.topic(db, anotherTopic)).revision }
                val directDissolve = propose("dissolve_topic", JSONObject().put("key", "direct-dissolve")
                    .put("id", anotherTopic).put("revision", otherRevision))
                assertEquals("committed", directDissolve.output.getString("status"))
                assertEquals(RunState.RUNNING, directDissolve.state)
            } finally {
                access.setEnabled(context, false)
            }
        }
    }

    @Test fun regroupingInvalidatesOldDissolveUndoEvenIfSourcesBecomeStandaloneAgain() = runBlocking {
        isolated { context, _, _, _ ->
            val original = MemorySegment("regroup-source", "ambient", 1_000, 2_000, "这条原文不能改动")
            MemoryStore.save(context, original)
            SessionStore.locked(context) { db ->
                fun createTopic(id: String) {
                    db.execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed) VALUES(?,?, '',1000,2000,1,1)",
                        arrayOf(id, id))
                    db.execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES(?,?)", arrayOf(original.id, id))
                }
                val originalJson = MemoryStore.read(db, original.id)?.json().toString()
                createTopic("old-topic")
                val firstDissolve = TopicChanges.plan(db, "old-topic", 1, null)
                TopicChanges.apply(db, firstDissolve)
                val pendingUndo = TopicChanges.undo(db, firstDissolve)

                createTopic("new-topic")
                db.execSQL("DELETE FROM memory_topic WHERE id='new-topic'")
                assertTrue(runCatching { TopicChanges.undo(db, firstDissolve) }.isFailure)
                assertTrue(runCatching { TopicChanges.verify(db, pendingUndo) }.isFailure)

                db.execSQL("DELETE FROM memory_topic_standalone WHERE memory_id=?", arrayOf(original.id))
                createTopic("new-topic")
                val secondDissolve = TopicChanges.plan(db, "new-topic", 1, null)
                TopicChanges.apply(db, secondDissolve)
                assertTrue(runCatching { TopicChanges.undo(db, firstDissolve) }.isFailure)
                val newUndo = TopicChanges.undo(db, secondDissolve)
                TopicChanges.apply(db, newUndo)
                assertEquals(listOf(original.id), MemoryTopics.sourceIds(db, "new-topic"))
                assertEquals(originalJson, MemoryStore.read(db, original.id)?.json().toString())

                val dissolveAgain = TopicChanges.undo(db, newUndo)
                TopicChanges.apply(db, dissolveAgain)
                assertTrue(runCatching { TopicChanges.undo(db, secondDissolve) }.isFailure)
                TopicChanges.undo(db, dissolveAgain)
                assertEquals(originalJson, MemoryStore.read(db, original.id)?.json().toString())
            }
        }
    }

    @Test fun dialogueDeletionRequiresConfirmationAndCanBeUndone() = runBlocking {
        isolated { context, source, run, workspace ->
            val (id, _) = create(context, run, workspace, "待删除的回忆")
            val note = read(context, run, workspace, id)
            val changes = JSONArray().put(JSONObject().put("operation", "delete")
                .put("id", id).put("revision", note.getInt("revision")))
            val deletion = call(context, run, "apply_changes", JSONObject().put("key", "delete-card").put("changes", changes))
            val waiting = SessionStore.execute(context, run, deletion) { db, active ->
                workspace.apply(db, active, deletion, workspace.plan(db, active, deletion, emptyMap()))
            }
            assertEquals(RunState.WAITING_USER, waiting.state)
            assertEquals(appText(R.string.approval_delete_card, "待删除的回忆"), waiting.output.getJSONArray("changes").getString(0))
            assertNotNull(CardRepository.get(context, id))
            val current = checkNotNull(CardRepository.get(context, source.id))
            val prompt = checkNotNull(ConversationCoordinator.operationApproval(context, current))
            val confirm = appText(R.string.approval_execute)
            assertEquals(listOf(appText(R.string.approval_delete_card, "待删除的回忆")), prompt.changes)
            val turnId = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
            assertNull(ConversationCoordinator.appendConversation(context, source.id, current.revision, turnId,
                floatArrayOf(0f), confirm, ClarificationAnswer("stale", selected = true, approve = true)))
            assertEquals(source.id, ConversationCoordinator.appendConversation(context, source.id, current.revision, turnId,
                floatArrayOf(0f), confirm, ClarificationAnswer(prompt.id, selected = true, approve = true)))
            val pending = checkNotNull(CardRepository.get(context, source.id))
            val pendingText = ConversationCoordinator.sessionPage(context, pending, null, null).messages.last().text
            assertTrue(pendingText.contains(prompt.changes.single()))
            assertTrue(pendingText.endsWith(confirm))
            val resumed = SessionStore.attach(context, pending)
            val plan = checkNotNull(resumed.proposal).getJSONObject("plan")
            val approval = call(context, resumed, "authorized_changes", JSONObject())
            val committed = SessionStore.execute(context, resumed, approval) { db, active ->
                workspace.apply(db, active, approval, plan, approved = true)
            }
            assertEquals("committed", committed.output.getString("status"))
            assertEquals(pendingText, ConversationCoordinator.sessionPage(context, null, null, null).messages.last { it.fromUser }.text)
            assertTrue(committed.output.getJSONArray("notes").getJSONObject(0).getBoolean("deleted"))
            assertNull(CardRepository.get(context, id))
            assertFalse(CardRepository.list(context).any { it.id == id })
            val changeId = committed.output.getString("change_id")
            val undo = call(context, resumed, "undo_changes", JSONObject().put("change_id", changeId))
            SessionStore.execute(context, resumed, undo) { db, active ->
                workspace.apply(db, active, undo, workspace.undoPlan(db, active, changeId))
            }
            assertEquals("待删除的回忆", CardRepository.get(context, id)?.text)
        }
    }

    @Test fun dialogueCanCancelReminderWithoutCompletingOrDeletingTask() = runBlocking {
        isolated { context, _, run, workspace ->
            val (id, _) = create(context, run, workspace, "提交报告")
            SessionStore.locked(context) {
                val root = checkNotNull(RecordStorage.metadata(context, id))
                root.put("category", "todo").put("reminderText", "提交报告")
                    .put("reminderAt", System.currentTimeMillis() + 3_600_000).put("suggestedReminderAt", 100)
                    .put("reminderState", "scheduled")
                RecordStorage.persist(context, id, root)
                RecordStorage.markChanged(context, id)
            }
            val task = read(context, run, workspace, id)
            val tool = call(context, run, "apply_changes", JSONObject().put("key", "cancel-reminder")
                .put("changes", JSONArray().put(JSONObject().put("operation", "cancel_reminder").put("id", id).put("revision", task.getInt("revision")))))
            val result = SessionStore.execute(context, run, tool) { db, active ->
                workspace.apply(db, active, tool, workspace.plan(db, active, tool, emptyMap()))
            }
            assertEquals("committed", result.output.getString("status"))
            val saved = checkNotNull(CardRepository.get(context, id))
            assertEquals("提交报告", saved.text)
            assertEquals("todo", saved.category)
            assertFalse(saved.archived)
            assertNull(saved.reminderAt)
            assertNull(saved.suggestedReminderAt)
            assertEquals("none", saved.reminderState)
        }
    }
    @Test fun usageMigrationPreservesRowsFromVersions21And22() {
        for (version in 21..22) verifyUsageMigration(version)
    }

    private fun verifyUsageMigration(version: Int) {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.cacheDir, "topic-migration-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir() = root }
        val path = File(com.locusable.admh.data.AppStorage.directory(context, "memory"), "admh.db")
        val helper = com.locusable.admh.data.RecordingDatabase.get(context)
        try {
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(path, null).use { db ->
                db.execSQL("CREATE TABLE ambient_memory(id TEXT PRIMARY KEY, text TEXT, audio_tags TEXT)")
                db.execSQL("CREATE TABLE memory_topic(id TEXT PRIMARY KEY)")
                db.execSQL("CREATE TABLE memory_topic_source(memory_id TEXT PRIMARY KEY,topic_id TEXT NOT NULL)")
                db.execSQL("CREATE TABLE memory_topic_standalone(memory_id TEXT PRIMARY KEY, dissolve_token TEXT)")
                db.execSQL("CREATE TABLE conversation_turn(source_id TEXT, text TEXT, clarification_answer TEXT)")
                db.execSQL("INSERT INTO conversation_turn VALUES('source','旧回答','确认')")
                db.execSQL("INSERT INTO ambient_memory VALUES('source','原文','[]')")
                db.execSQL("INSERT INTO memory_topic_standalone VALUES('source',NULL)")
                db.version = version
            }
            val db = helper.writableDatabase
            assertEquals(com.locusable.admh.data.RecordingDatabase.VERSION, db.version)
            db.rawQuery("SELECT count(*) FROM token_usage", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
            db.rawQuery("SELECT text,clarification_answer FROM conversation_turn", null).use {
                assertTrue(it.moveToFirst())
                assertEquals("旧回答", it.getString(0))
                assertEquals("确认", it.getString(1))
            }
            db.rawQuery("SELECT m.text,m.audio_tags,u.dissolve_token FROM ambient_memory m JOIN memory_topic_standalone u ON m.id=u.memory_id",
                null).use {
                assertTrue(it.moveToFirst())
                assertEquals("原文", it.getString(0))
                assertEquals("[]", it.getString(1))
                assertTrue(it.isNull(2))
                assertFalse(it.moveToNext())
            }
        } finally {
            helper.close()
            root.deleteRecursively()
        }
    }

    @Test fun unsupportedDatabaseVersionIsRejectedWithoutDeletingContent() {
        val base = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val root = java.io.File(base.cacheDir, "schema-check-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val context = object : android.content.ContextWrapper(base) { override fun getFilesDir() = root }
        val helper = com.locusable.admh.data.RecordingDatabase.get(context)
        val path = java.io.File(com.locusable.admh.data.AppStorage.directory(context, "memory"), "admh.db")
        try {
            helper.writableDatabase.apply {
                execSQL("CREATE TABLE retained_probe(value TEXT NOT NULL)")
                execSQL("INSERT INTO retained_probe VALUES ('retained')")
                version = 17
            }
            helper.close()
            assertTrue(runCatching { helper.writableDatabase }.isFailure)
            android.database.sqlite.SQLiteDatabase.openDatabase(path.absolutePath, null,
                android.database.sqlite.SQLiteDatabase.OPEN_READONLY).use { db ->
                assertEquals(17, db.version)
                db.rawQuery("SELECT value FROM retained_probe", null).use {
                    assertTrue(it.moveToFirst())
                    assertEquals("retained", it.getString(0))
                }
            }
        } finally { helper.close(); root.deleteRecursively() }
    }

}
