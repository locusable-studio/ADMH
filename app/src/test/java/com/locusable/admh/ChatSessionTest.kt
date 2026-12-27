package com.locusable.admh

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.data.settings.memoryDisplayPreferences
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.ui.memory.ChatClient
import com.locusable.admh.ui.memory.JournalChatModel
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class ChatSessionTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = File(app.filesDir, UUID.randomUUID().toString())
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private var serial = 0

    @Before fun setup() {
        AppLanguage.initialize(app)
        memoryDisplayPreferences(context).edit().putBoolean("semantic-search",false).commit()
        JournalPermissions.setAutoApplyDangerous(context,false)
    }

    @After fun close() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    private fun call(name: String, args: JSONObject) = JSONObject().put("status","completed")
        .put("output",JSONArray().put(JSONObject().put("type","function_call")
            .put("name",name).put("call_id","step-${++serial}").put("arguments",args.toString()))).toString()

    private fun begin(text: String) = db.inTransaction {
        ChatSession.start(this,JournalStore.saveMessage(this,true,text,emptyList(),emptyList()),
            JournalPermissions.autoApplyDangerous(context))
    }

    private suspend fun waitFor(test: () -> Boolean) = withTimeout(10000) {
        while (!test()) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(5)
        }
    }

    private fun model(summary: suspend (List<JournalMessage>) -> String = { error("unexpected summary") },
        respond: suspend (JournalTurn) -> JournalAgent.Answer) = JournalChatModel(client=object : ChatClient() {
        override suspend fun ready(context: Context) = true
        override suspend fun answer(context: Context, turn: JournalTurn, preview: (String) -> Unit,
            onPlan: () -> Unit, progress: (String) -> Unit) = respond(turn)
        override suspend fun summary(context: Context, rows: List<JournalMessage>) = summary(rows)
    })

    private suspend fun JournalChatModel.reopen() {
        RecordingDatabase.get(context).close()
        timeline.refresh(context,JournalStore.changes.value,50)
        recoverTurn(context)
        waitFor { !busy }
    }

    private suspend fun run(turn: JournalTurn, response: (JSONObject) -> String) =
        JournalAgent.ask(context,turn.question,AiConfig(model="replay"),turn=turn,
            request={ _,_,body -> response(body.getJSONArray("input").let { it.getJSONObject(it.length()-1) }) },
            progress={})

    @Test fun recoveredWritesRequireDetailsThatActuallyReachedTheModel() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val at = System.currentTimeMillis()-1000
        val id = JournalStore.put(db,null,at,EntryDraft("银湾复盘","甲".repeat(13000)),null)
        val other = JournalStore.put(db,null,at,EntryDraft("北岸复盘","乙".repeat(8400)),null)
        val codes = JournalId.BLOCK.codes(db,listOf(id,other))
        val code = codes.getValue(id)
        suspend fun attempt(evict: Boolean) {
            val active = begin("把银湾复盘的标题改为银湾总结")
            val trace = checkNotNull(active.session).trace(context,active)
            suspend fun record(name: String, args: JSONObject) {
                val calls = listOf(ToolCall("step",name,args))
                trace.started(calls)
                trace.settled(calls,listOf(JSONObject()))
            }
            record("search_journal",JSONObject().put("query","复盘"))
            record("read_journal",JSONObject().put("id",code))
            if (evict) record("read_journal",JSONObject().put("id",codes.getValue(other)))
            val restored = checkNotNull(ChatSession.restore(db,checkNotNull(ChatLog.head(db)),true)?.turn)
            var step = 0
            val answer = run(restored) { last ->
                if (last.has("content")) {
                    val recovered = JSONObject(last.getString("content")).getJSONArray("recovered_reads")
                    if (evict) assertFalse(recovered.toString().contains("银湾复盘"))
                    else assertTrue(recovered.getJSONObject(recovered.length()-1).getBoolean("truncated"))
                }
                when (step++) {
                    0 -> call("skill",JSONObject().put("name","journal"))
                    1,3 -> call("update_journal",JSONObject().put("block_id",code).put("title","银湾总结"))
                    2 -> {
                        val rejected = JSONObject(last.getString("output"))
                        assertFalse(rejected.has("action_id"))
                        assertTrue(rejected.getString("error").contains("读取目标详情"))
                        call("read_journal",JSONObject().put("id",code))
                    }
                    4 -> call("answer_journal",JSONObject().put("links",JSONArray().put(code))
                        .put("action_id",JSONObject(last.getString("output")).getString("action_id"))
                        .put("answer","银湾总结").put("applied_answer","标题已改为银湾总结。"))
                    else -> throw AssertionError("Unexpected tool result")
                }
            }
            assertNotNull(answer.confirmation)
            assertTrue(answer.autoApplyAllowed)
        }
        attempt(evict=false)
        JournalStore.put(db,JournalStore.blocks(db,id=id).single(),at,EntryDraft("银湾复盘","甲".repeat(8400)),null)
        attempt(evict=true)
    }

    @Test fun correctedRangeStillRequiresANewSearchAfterRestart() = runBlocking {
        val initial = begin("查五月二日的安排")
        var step = 0
        fun range(date: String) = call("resolve_search_date_range",JSONObject().put("date",date))
        fun emptyAnswer() = call("answer_journal",JSONObject().put("answer","没有记录").put("links",JSONArray()))
        try {
            run(initial) {
                when (step++) {
                    0 -> range("2026-05-01")
                    1 -> call("search_journal",JSONObject().put("query","旧条件"))
                    2 -> range("2026-05-32")
                    3 -> range("2026-05-02")
                    else -> throw IOException()
                }
            }
            fail()
        } catch (_: IOException) {}
        val restored = checkNotNull(ChatSession.restore(db,checkNotNull(ChatLog.head(db)),false)?.turn)
        step = 0
        run(restored) {
            when (step++) {
                0 -> {
                    val payload = JSONObject(it.getString("content"))
                    assertTrue(payload.getJSONObject("active_range").getString("from").startsWith("2026-05-02"))
                    assertFalse(payload.toString().contains("旧条件"))
                    emptyAnswer()
                }
                1 -> {
                    assertTrue(JSONObject(it.getString("output")).has("error"))
                    call("search_journal",JSONObject())
                }
                else -> emptyAnswer()
            }
        }
        assertEquals(3,step)
    }

    @Test fun upgradePreservesMessagesAndLinksAndStaleReceiptsRollback() = runBlocking {
        val id = JournalStore.put(db,null,100,EntryDraft("会场"),null)
        JournalStore.message(context,true,"之前的安排")
        JournalStore.message(context,false,"会场",listOf(id))
        val original = JournalStore.messages(db)
        db.execSQL("DROP TABLE journal_chat_event")
        db.version = 22
        RecordingDatabase.get(context).close()
        assertEquals(23,db.version)
        assertEquals(original,JournalStore.messages(db))
        val old = checkNotNull(begin("查询场地").session).log
        val current = checkNotNull(begin("查询时间").session).log
        assertEquals("superseded",old.events(db).last().kind)
        assertThrows(IllegalStateException::class.java) {
            db.inTransaction {
                JournalStore.put(this,null,200,EntryDraft("过时的操作"),null)
                JournalStore.saveMessage(this,false,"过时的回执",emptyList(),emptyList())
                old.append(this,"end")
            }
        }
        assertEquals(listOf(id),JournalStore.blocks(db).map { it.id })
        assertEquals(current.questionId,JournalStore.messages(db).first().id)
        assertTrue(JournalStore.clear(context))
        assertEquals(0,db.rawQuery("SELECT * FROM journal_chat_event",null).use { it.count })
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun interruptedReadsReopenTheRightDayAndRefreshEvidenceWithoutSavingToolBodies() = runBlocking {
        val date = LocalDate.now().minusDays(1)
        val time = date.atTime(12,0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = JournalStore.put(db,null,time,EntryDraft("银湾","旧地点甲楼"),null)
        val code = JournalId.BLOCK.codes(db,listOf(id)).getValue(id)
        val active = begin("昨天银湾在哪开会")
        var step = 0
        try {
            run(active) {
                when (++step) {
                    1 -> call("resolve_search_date_range",JSONObject().put("date",date.toString()))
                    2 -> call("search_journal",JSONObject().put("query","银湾"))
                    3 -> call("read_journal",JSONObject().put("id",code))
                    else -> throw IOException()
                }
            }
            fail()
        } catch (_: IOException) {}
        val session = checkNotNull(active.session)
        session.trace(context,active).started(listOf(ToolCall("new","read_source",JSONObject())))
        val saved = session.log.events(db).joinToString { it.data.toString() }
        assertFalse(saved.contains("旧地点甲楼"))
        assertFalse(saved.contains("昨天银湾在哪开会"))
        JournalStore.put(db,JournalStore.blocks(db).single(),time,EntryDraft("银湾","新地点乙楼"),null)
        var requests = 0
        val restored = model { turn ->
            assertEquals(active.now,turn.now)
            run(turn) {
                assertEquals(1,++requests)
                val payload = JSONObject(it.getString("content"))
                assertEquals("read_source",payload.getJSONArray("interrupted_tools").getString(0))
                assertTrue(payload.getJSONObject("active_range").getString("from").startsWith(date.toString()))
                assertTrue(payload.getJSONArray("recovered_reads").toString().contains("新地点乙楼"))
                call("answer_journal",JSONObject().put("answer","乙楼").put("links",JSONArray().put(code)))
            }
        }
        restored.reopen()
        assertNull(restored.error)
        assertEquals(1,requests)
        assertEquals(listOf(id),JournalStore.messages(db).first().links)
        assertEquals(2,JournalStore.messages(db).size)
        assertNull(ChatLog.head(db))
    }

    @Test fun toolLoopRestoresThePlanBeforeItsFirstTaskAndKeepsThePromptPrefix() = runBlocking {
        val initial = begin("查银湾和北岸的安排")
        val requests = mutableListOf<JSONObject>()
        suspend fun drive(turn: JournalTurn) = JournalAgent.ask(context,turn.question,
            AiConfig(model="gpt-6-luna"),turn=turn,progress={},request={ _,_,body ->
                requests.add(body)
                when (requests.size) {
                    1 -> call("skill",JSONObject().put("name","task_planning"))
                    2 -> call(JournalTurn.PLAN,parts("查银湾","查北岸"))
                    3 -> throw IOException()
                    4,5 -> {
                        val index = requests.size-4
                        val payload = JSONObject(body.getJSONArray("input").getJSONObject(1).getString("content"))
                        val tasks = payload.getJSONObject("task_list").getJSONArray("tasks")
                        assertEquals("in_progress",tasks.getJSONObject(index).getString("status"))
                        assertEquals(listOf("查银湾","查北岸")[index],turn.current)
                        call("answer_journal",JSONObject().put("task_number",index+1).put("links",JSONArray())
                            .put("answer",listOf("银湾周三","北岸周四")[index]))
                    }
                    else -> throw AssertionError("The planner must not repeat")
                }
            })
        try {
            drive(initial)
            fail()
        } catch (_: IOException) {}
        val restored = model(summary={ "银湾周三，北岸周四。" }) { drive(it) }
        restored.reopen()
        assertNull(restored.error)
        assertEquals(5,requests.size)
        val before = requests[0]
        val after = requests[3]
        assertEquals(before.getJSONArray("tools").toString(),after.getJSONArray("tools").toString())
        val a = before.getJSONArray("input")
        val b = after.getJSONArray("input")
        assertEquals(a.getJSONObject(0).toString(),b.getJSONObject(0).toString())
        assertNotEquals(a.getJSONObject(1).toString(),b.getJSONObject(1).toString())
        assertEquals(2,JournalStore.messages(db).first().plan?.done)
        assertNull(ChatLog.head(db))
    }

    @Test fun steeringCancelsOldAnswersAndPersistsOrderedInstructionsEvenBeforeNextReply() = runBlocking {
        val received = mutableListOf<String>()
        var cancelled = 0
        val running = model { turn ->
            received.add(turn.question)
            try {
                awaitCancellation()
            } finally {
                ++cancelled
            }
        }
        val lines = listOf("帮我改会议时间","先别改，只查安排","只查昨天")
        for ((i,text) in lines.withIndex()) {
            running.updateDraft(text)
            running.ask(context)
            waitFor { received.size == i+1 }
            assertEquals("",running.draft)
            assertEquals(i,cancelled)
        }
        val restored = model { turn ->
            run(turn) {
                val payload = JSONObject(it.getString("content"))
                val inputs = payload.getJSONArray("user_instructions")
                assertEquals(lines, List(inputs.length()) { i -> inputs.getJSONObject(i).getString("text") })
                assertEquals(lines.joinToString("\n"),turn.question)
                call("answer_journal",JSONObject().put("answer","昨天的安排").put("links",JSONArray()))
            }
        }
        restored.reopen()
        running.stop(context)
        waitFor { !running.busy }
        assertEquals(3,cancelled)
        assertNull(restored.error)
        assertNull(ChatLog.head(db))
        assertEquals(lines + "昨天的安排",JournalStore.messages(db).reversed().map { it.text })
    }

    @Test fun stopIsDurableAndSilencesLateResults() = runBlocking {
        val running = model {
            try { awaitCancellation() } catch (_: CancellationException) {
                JournalAgent.Answer("迟到的回复",emptyList())
            }
        }
        running.ask(context,"查一下")
        waitFor { running.asking }
        running.stop(context)
        waitFor { !running.busy }
        assertTrue(running.stopped)
        assertNull(ChatLog.head(db))
        model { throw AssertionError() }.reopen()
        assertTrue(JournalStore.messages(db).single().user)
    }

    @Test fun retryRepairsAnInvalidRangeAndNeverReplaysAPreparedWrite() = runBlocking {
        var attempts = 0
        val model = model { turn ->
            val trace = checkNotNull(turn.session).trace(context,turn)
            if (++attempts == 1) {
                suspend fun record(name: String, args: JSONObject, output: JSONObject) {
                    val calls = listOf(ToolCall("ignored",name,args))
                    trace.started(calls)
                    trace.settled(calls,listOf(output))
                }
                record("resolve_search_date_range",JSONObject().put("date","2026-05-01"),JSONObject())
                record("create_journal",JSONObject().put("title","旧计划正文"),JSONObject().put("action_id","old-handle"))
                record("resolve_search_date_range",JSONObject().put("date","bad"),JSONObject().put("error","invalid"))
                throw IOException()
            }
            var step = 0
            run(turn) {
                if (++step == 1) {
                    val payload = JSONObject(it.getString("content"))
                    assertTrue(payload.getBoolean("range_invalid"))
                    assertFalse(payload.has("active_range"))
                    assertFalse(payload.has("recovered_reads"))
                    assertEquals("create_journal",payload.getJSONArray("interrupted_tools").getString(0))
                    call("resolve_search_date_range",JSONObject().put("date","2026-05-02"))
                } else if (step == 2) call("search_journal",JSONObject())
                else call("answer_journal",JSONObject().put("answer","没有匹配记录").put("links",JSONArray()))
            }
        }
        model.ask(context,"查五月二日的计划")
        waitFor { !model.busy }
        val log = checkNotNull(ChatLog.head(db)).events(db).joinToString { it.data.toString() }
        assertFalse(log.contains("old-handle"))
        assertFalse(log.contains("旧计划正文"))
        model.ask(context,model.failedQuestion,retry=true)
        waitFor { !model.busy }
        assertEquals(2,attempts)
        assertNull(model.error)
        assertTrue(JournalStore.blocks(db).isEmpty())
        assertEquals(2,JournalStore.messages(db).size)
        assertNull(ChatLog.head(db))
    }

    @Test fun correctionIsDurableWhileTheOldProviderFinishesAndReceiptsRemainVisible() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val waiting = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val question = "新增读书分类并查全部记录"
        val correction = "只看上周"
        val model = model { turn ->
            when {
                turn.question != question -> run(turn) {
                    val payload = JSONObject(it.getString("content"))
                    val receipt = payload.getJSONArray("prior_results").getJSONObject(0)
                    assertEquals("新增读书分类",receipt.getString("task"))
                    assertTrue(receipt.getString("applied_action").isNotBlank())
                    assertFalse(payload.has("task_list"))
                    call("answer_journal",JSONObject().put("answer","上周共两条").put("links",JSONArray()))
                }
                turn.index == 0 -> {
                    turn.planner {}.execute(parts("新增读书分类","查全部记录",writes=setOf(1)))
                    category(turn)
                }
                else -> {
                    waiting.complete(Unit)
                    withContext(NonCancellable) { release.await() }
                    JournalAgent.Answer("旧回复",emptyList())
                }
            }
        }
        model.ask(context,question)
        waitFor { waiting.isCompleted }
        model.ask(context,correction)
        try {
            waitFor { JournalStore.messages(db).first().text == correction }
            val log = checkNotNull(ChatLog.head(db))
            assertEquals("$question\n$correction",ChatSession.restore(db,log,true)?.turn?.question)
        } finally {
            release.complete(Unit)
        }
        waitFor { !model.busy }
        assertNull(model.error)
        assertEquals(listOf(question,"已增加读书分类",correction,"上周共两条"),
            JournalStore.messages(db).reversed().map { it.text })
        assertEquals(1,JournalStore.messages(db).count { it.committed })
        assertEquals(1,JournalHistory.list(db,0).size)
    }

    @Test fun manualReviewCanBeSavedOnceAfterRecoveryAndAutomationSwitchCancelsTheNext() = runBlocking {
        val first = model { category(it) }
        first.ask(context,"新增读书分类")
        waitFor { !first.busy }
        val next = model { category(it) }
        next.reopen()
        next.ask(context,next.failedQuestion,retry=true)
        waitFor { !next.busy }
        assertNotNull(next.confirmation)
        next.save(context)
        waitFor { !next.busy }
        assertNull(next.error)
        assertNull(ChatLog.head(db))
        assertEquals(1,JournalStore.messages(db).count { it.committed })
        val another = model {
            val proposal = JournalCategories.save(context,JournalCategories.list(db),null,"游泳","游泳记录","work")
            JournalAgent.Answer("新增分类",emptyList(),confirmation=proposal,appliedText="已增加游泳分类")
        }
        another.ask(context,"新增游泳分类")
        waitFor { !another.busy }
        assertNotNull(another.confirmation)
        JournalPermissions.setAutoApplyDangerous(context,true)
        another.onAutomationEnabled(context)
        waitFor { !another.busy }
        assertNull(another.confirmation)
        assertNull(ChatLog.head(db))
        assertFalse(JournalCategories.list(db).any { it.name == "游泳" })
    }

    private suspend fun category(turn: JournalTurn): JournalAgent.Answer {
        val proposal = JournalCategories.save(context,JournalCategories.list(db),null,"读书","阅读记录","work")
        return JournalAgent.Answer("新增分类",emptyList(),confirmation=proposal,
            autoApplyAllowed=turn.autoApplyAtSend,appliedText="已增加读书分类")
    }

    @Test fun onlyPendingTasksResumeAfterWriteAndOnlySummaryResumesAfterLastAnswer() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val first = model { turn ->
            if (turn.index > 0) throw IOException()
            turn.planner {}.execute(parts("新增读书分类","查询读书记录",writes=setOf(1)))
            category(turn)
        }
        first.ask(context,"新增读书分类并查记录")
        waitFor { !first.busy }
        assertEquals(R.string.j_request_failed,first.error)
        assertEquals(1,JournalCategories.list(db).count { it.name == "读书" })
        val second = model(summary={ throw IOException() }) { turn ->
            assertEquals(1,turn.index)
            val done = checkNotNull(turn.state()).getJSONArray("tasks").getJSONObject(0)
            assertEquals("applied",done.getString("status"))
            assertEquals("已增加读书分类",done.getString("result"))
            JournalAgent.Answer("共两条",emptyList())
        }
        second.reopen()
        assertNull(second.error)
        assertNotNull(second.summaryError)
        val last = model(summary={ rows ->
            assertEquals(3,rows.size)
            assertEquals(1,rows.count { it.committed })
            "读书分类已增加，共两条。"
        }) { throw AssertionError("No task should run twice") }
        last.reopen()
        assertNull(last.summaryError)
        assertEquals("读书分类已增加，共两条。",JournalStore.messages(db).first().plan?.aiSummary)
        assertNull(ChatLog.head(db))
    }

    @Test fun enablingAutomationDoesNotReopenAPreviousReviewOrRunItsFollowups() = runBlocking {
        val first = model { turn ->
            turn.planner {}.execute(parts("新增读书分类","查读书记录",writes=setOf(1)))
            category(turn)
        }
        first.ask(context,"新增读书分类并查记录")
        waitFor { !first.busy }
        assertNotNull(first.confirmation)
        JournalPermissions.setAutoApplyDangerous(context,true)
        val next = model { throw AssertionError() }
        next.reopen()
        assertNull(next.confirmation)
        assertNull(ChatLog.head(db))
        assertFalse(JournalCategories.list(db).any { it.name == "读书" })
    }

    @Test fun reviewMustBeRebuiltBeforeManualSaveAndSkipSurvivesInterruption() = runBlocking {
        val first = model { turn ->
            turn.planner {}.execute(parts("新增读书分类","查读书记录",writes=setOf(1)))
            category(turn)
        }
        first.ask(context,"新增读书分类并查记录")
        waitFor { !first.busy }
        val next = model { turn -> if (turn.index == 0) category(turn) else throw IOException() }
        next.reopen()
        assertNull(next.confirmation)
        assertEquals(R.string.j_answer_interrupted,next.error)
        next.ask(context,next.failedQuestion,retry=true)
        waitFor { !next.busy }
        assertNotNull(next.confirmation)
        assertEquals(2,JournalStore.messages(db).size)
        next.skip(context)
        waitFor { !next.busy }
        val last = model(summary={ "记录查询完成。" }) { turn ->
            assertEquals(1,turn.index)
            assertEquals(ChatPlan.Result.SKIPPED,turn.checklist(1)?.results?.single())
            JournalAgent.Answer("没有记录",emptyList())
        }
        last.reopen()
        assertNull(last.error)
        assertNull(ChatLog.head(db))
        assertFalse(JournalCategories.list(db).any { it.name == "读书" })
    }
}
