package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import androidx.lifecycle.SavedStateHandle
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.ai.*
import com.locusable.admh.application.memory.*
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.ui.memory.JournalChatModel
import com.locusable.admh.ui.memory.chatGroups
import com.locusable.admh.widget.WidgetSize
import com.locusable.admh.widget.journalWidgetRows
import com.locusable.admh.widget.widgetCollection
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class JournalRecoveryTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = File(app.filesDir, UUID.randomUUID().toString())
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
    }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private val folder get() = AppStorage.directory(context, "recordings/ambient")
    private val day = ZonedDateTime.of(2026, 12, 10, 10, 0, 0, 0, ZoneOffset.UTC)
    private val at = day.toInstant().toEpochMilli()

    @Before fun setup() = AppLanguage.initialize(app)

    @After fun close() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    @Test fun shortAliasesCanBeGroundedAcrossSourcesAndUndone() = runBlocking {
        val rows = listOf(MemorySegment("a","session",at,at+900,"项目正式定名为远洋计划"),
            MemorySegment("b","session",at+1000,at+1900,"组里一直管它叫蓝鲸，月底交付"))
        MemoryStore.saveSegments(context,rows)
        val result = JSONObject("""{"events":[{"topics":[{"title":"项目命名","merge_into":"","body":"月底交付","kind":"note",
            "pages":[],"sources":["a","b"],"people":[],"related":[],"entities":[{"action":"create","mention":"蓝鲸",
            "canonical_name":"远洋计划","page_id":"","sources":["b"],"add_alias":true}]}]}],"page_descriptions":[]}""")
        val drafts = JournalAgent.parse(result,rows,emptyList())
        JournalStore.commit(context,rows,drafts)
        val catalog = JournalStore.entityCatalog(db)
        val page = requireNotNull(catalog.exact("远洋计划"))
        assertEquals(page,catalog.exact("蓝鲸"))
        assertEquals(setOf(page.id),JournalStore.blocks(db).single().pages)
        JournalHistory.undo(JournalHistory.list(db,0).single(),"撤销").apply(context)
        assertNull(JournalStore.entityCatalog(db).exact("蓝鲸"))
    }

    @Test fun localPageVectorsCanRecallDifferentWordingWithoutDisplacingExplicitNames() = runBlocking {
        with(JournalStore) {
            db.insertPage("z","远洋计划","乘船出海")
            db.insertPage("a","文具","纸笔")
        }
        JournalStore.put(db,null,at,EntryDraft("记录",pages=setOf("z","a")),null)
        val vector = FloatArray(384).apply { this[0] = 1f }
        val doc = JournalVectors.pending(context).single { it.type == "page" && it.id == "z" }
        JournalVectors.save(context,doc,vector)
        val catalog = JournalStore.entityCatalog(db)
        val ids = JournalRecall.pages(db,listOf(vector))
        assertTrue(JournalRecall.pages(db,emptyList()).isEmpty())
        assertEquals(listOf("z"),ids)
        assertEquals(listOf("z"),catalog.select("启航",semantic=ids).map { it.id })
        assertEquals(listOf("a"),catalog.select("文具",semantic=ids,limit=1).map { it.id })
        assertEquals(listOf("z"),catalog.select("远洋计划和纸笔",semantic=listOf("a"),limit=1).map { it.id })
        assertTrue(catalog.select("启航").isEmpty())
    }

    @Test fun adjacentEntityIsUsableInTheNextBatchWithoutRepeatingItsNameOrDescription() = runBlocking {
        with(JournalStore) { db.insertPage("planet","远洋计划","研究航线") }
        val first = MemorySegment("one","room",at,at+500,"远洋计划定在下周一启动")
        MemoryStore.save(context,first)
        JournalStore.commit(context,listOf(first),listOf(EntryDraft("启动",sources=setOf(first.id),pages=setOf("planet"))))
        MemoryStore.save(context,MemorySegment("two","room",at+1000,at+1500,"另外给它追加三万元预算"))
        var calls = 0
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,AiConfig(model="replay-only"),{}) { _,_,request ->
            calls++
            val input = request.getJSONArray("input")
            val data = JSONObject(input.getJSONObject(input.length()-1).getString("content"))
            val pages = JSONObject(input.getJSONObject(input.length()-2).getString("content")).getJSONArray("pages")
            val code = pages.getJSONArray(0).getString(0)
            assertEquals(code,data.getJSONArray("existing_blocks").getJSONObject(0).getJSONArray("page_ids").getString(0))
            val source = data.getJSONArray("segments").getJSONObject(0).getString("id")
            val args = JSONObject("""{"events":[{"topics":[{"title":"追加预算","merge_into":"","body":"追加三万元","kind":"note",
                "pages":["$code"],"sources":["$source"],"people":[],"related":[]}]}],"page_descriptions":[]}""")
            val call = JSONObject().put("type","function_call").put("call_id","t").put("name","organize_journal")
                .put("arguments",args.toString())
            JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
        })
        assertEquals(1,calls)
        assertEquals(2,JournalStore.blocks(db,page="planet").size)
        assertEquals("研究航线",JournalStore.pages(db).single().description)
    }

    @Test fun entityFollowUpUsesOnlyVerifiedIdsAndPreferenceChangesNeedAFreshRead() = runBlocking {
        with(JournalStore) {
            db.insertPage("p","林澈","设计师")
            db.insertPage("other","原型","林澈负责")
        }
        JournalStore.put(db,null,at,EntryDraft("评审",pages=setOf("p","other")),null)
        val turn = JournalTurn("给刚才那位加个别名小林，以后开会只记结论",true)
        val read = mutableMapOf<String,JournalBlock>()
        val pages = mutableMapOf<String,JournalPage>()
        val actions = JournalChangeTools(context,turn.question,read,pages) {}
        val policy = JournalWritePolicy(turn,read,emptyMap()) { true }
        val handlers = journalTools(context,ConversationTime(day),read,mutableMapOf(),pages,actions,turn) {}
        val tools = turn.sources.tools(context,policy.guard(handlers))
        val hits = tools.getValue("search_entities").execute(JSONObject().put("query","林澈")).getJSONArray("entities")
        suspend fun alias(index: Int) = tools.getValue("create_entity_alias").execute(JSONObject()
            .put("entity_id",hits.getJSONObject(index).getString("entity_id")).put("alias","小林"))
        assertFalse(hits.getJSONObject(1).getBoolean("verified_for_edit"))
        assertTrue(runCatching { alias(1) }.isFailure)
        val id = alias(0).getString("action_id")
        val answer = JournalAgent.Answer("小林",emptyList(),confirmation=actions.select(id))
        val checked = policy.validate(id,answer)
        assertTrue(checked.autoApplyAllowed)
        requireNotNull(checked.confirmation).apply(context)
        assertEquals("p",JournalStore.entityCatalog(db).exact("小林")?.id)
        val prefs = tools.getValue("create_preference")
        val args = JSONObject().put("text","会议记录只保留结论").put("revision",0)
        assertTrue(runCatching { prefs.execute(args) }.isFailure)
        tools.getValue("read_preference").execute(JSONObject())
        val handle = prefs.execute(args).getString("action_id")
        val proposal = requireNotNull(actions.select(handle))
        assertTrue(com.locusable.admh.data.session.ConversationMemory.replace(context,0,"保留进展"))
        assertTrue(runCatching { proposal.apply(context) }.isFailure)
        assertTrue(runCatching { prefs.execute(args) }.isFailure)
    }

    @Test fun versionTwentyRetainsCodesAndDeletedHighWaterMarks() {
        val file = File(AppStorage.directory(context,"memory"),"journal.db")
        SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.execSQL("""CREATE TABLE ambient_memory(seq INTEGER PRIMARY KEY AUTOINCREMENT,
                id TEXT NOT NULL UNIQUE,session_id TEXT,started_at INTEGER,ended_at INTEGER,text TEXT)""")
            old.execSQL("INSERT INTO ambient_memory VALUES(17,'source','session',1,2,'讨论发布计划')")
            old.execSQL("CREATE TABLE recording_session(seq INTEGER PRIMARY KEY AUTOINCREMENT,id TEXT NOT NULL UNIQUE)")
            old.execSQL("INSERT INTO recording_session VALUES(31,'removed')")
            old.execSQL("DELETE FROM recording_session")
            old.version = 20
        }
        assertEquals("S17",JournalId.SOURCE.codes(db,listOf("source"))["source"])
        assertEquals("A32",JournalId.SESSION.codes(db,listOf("session"))["session"])
        assertEquals(33L,db.compileStatement("""SELECT count(*) FROM sqlite_master WHERE type='table'
            AND instr(sql,'ID INTEGER PRIMARY KEY AUTOINCREMENT')>0""").simpleQueryForLong())
        assertFalse(db.rawQuery("PRAGMA foreign_key_check",null).use { it.moveToFirst() })
    }

    @Test fun widgetReceivesTodaysTreeWithStableDatabaseIdsAtEverySize() {
        val today = MemoryDay(day.toLocalDate(),day.zone)
        fun rows() = journalWidgetRows(JournalStore.dayHeadings(db,today),day.zone)
        assertEquals(0,widgetCollection(app,WidgetSize.NARROW,rows()).itemCount)
        JournalStore.put(db,null,today.start-1,EntryDraft("前一天"),null)
        val root = JournalStore.put(db,null,at,EntryDraft("发布安排"),null)
        JournalStore.put(db,null,at+1,EntryDraft("回滚方案"),root)
        val entries = rows()
        assertEquals(listOf(0,1),entries.map { it.depth })
        assertEquals(listOf(2L,3L),entries.map { it.number })
        for (size in WidgetSize.entries) {
            val items = widgetCollection(app,size,entries)
            assertEquals(2,items.itemCount)
            assertEquals(2L,items.getItemId(0))
            assertEquals(3L,items.getItemId(1))
        }
    }

    @Test fun chatCreatesAndUpdatesCategoriesWithoutASecondModelDecision() = runBlocking {
        val initial = JournalCategories.list(db)
        suspend fun submit(sent: Boolean, enabled: Boolean, update: Boolean = false, stale: Boolean = false): JournalChatModel {
            val question = if (update) "把跑步里程改为跑步距离" else "帮我增加个类型，专门收每天跑了多远"
            val before = JournalCategories.list(db)
            JournalPermissions.setAutoApplyDangerous(context, sent)
            val turn = JournalTurn(question, JournalPermissions.autoApplyDangerous(context))
            var step = 0
            val answer = JournalAgent.ask(context, question, AiConfig(model = "replay-only"), turn = turn,
                request = { _, _, body ->
                    val available = body.getJSONArray("tools")
                    assertFalse((0 until available.length()).any { available.getJSONObject(it).getString("name") == JournalTurn.PLAN })
                    val input = body.getJSONArray("input")
                    val last = input.getJSONObject(input.length() - 1)
                    val (name, args) = when (++step) {
                        1 -> "skill" to JSONObject().put("name", "categories")
                        2 -> "search_categories" to JSONObject()
                        3 -> if (update) {
                            val rows = JSONObject(last.getString("output")).getJSONArray("categories")
                            val id = rows.getJSONObject(rows.length() - 1).getString("category_id")
                            "update_category" to JSONObject().put("category_id", id).put("name", "跑步距离")
                        } else {
                            "create_category" to JSONObject().put("name", "跑步里程")
                                .put("description", "每次跑步的距离").put("icon_key", "heart")
                        }
                        4 -> "answer_journal" to JSONObject().put("answer", if (update) "已准备修改名称" else "跑步里程")
                            .put("applied_answer", if (update) "分类现在叫「跑步距离」，收录规则没变。" else "「跑步里程」会记录每次跑了多远。")
                            .put("links", JSONArray())
                            .put("action_id", JSONObject(last.getString("output")).getString("action_id"))
                        else -> throw AssertionError("Unexpected request after answer_journal")
                    }
                    val call = JSONObject().put("type", "function_call").put("name", name)
                        .put("call_id", "step-$step").put("arguments", args.toString())
                    JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
                }, progress = {})
            assertEquals(4, step)
            assertEquals(sent, answer.autoApplyAllowed)
            assertEquals(before, JournalCategories.list(db))
            JournalPermissions.setAutoApplyDangerous(context, enabled)
            if (stale) {
                val row = before.last()
                JournalCategories.save(context, before, row, row.name, "户外跑步距离", row.icon).apply(context)
            }
            return JournalChatModel().also {
                it.handleAnswer(context, answer, autoApplyAtSend = turn.autoApplyAtSend)
                when {
                    enabled && !sent -> assertEquals(R.string.j_auto_apply_changed, it.error)
                    stale -> assertEquals(R.string.j_conflict, it.error)
                    else -> assertNull(it.error)
                }
            }
        }
        assertNull(submit(false, true).confirmation)
        val old = submit(true, false)
        assertNotNull(old.confirmation)
        JournalPermissions.setAutoApplyDangerous(context, true)
        old.onAutomationEnabled(context)
        assertNull(old.confirmation)
        assertEquals(initial, JournalCategories.list(db))
        assertNull(submit(true, true).confirmation)
        assertEquals("「跑步里程」会记录每次跑了多远。", JournalStore.messages(db).first().text)
        assertEquals(initial.size + 1, JournalCategories.list(db).size)
        val created = JournalCategories.list(db).last()
        assertEquals("跑步里程", created.name)
        assertNull(submit(true, true, update = true, stale = true).confirmation)
        assertFalse(JournalStore.messages(db).any { "分类现在叫" in it.text })
        val edited = created.copy(description = "户外跑步距离")
        assertEquals(edited, JournalCategories.list(db).last())
        assertNull(submit(true, true, update = true).confirmation)
        assertEquals("分类现在叫「跑步距离」，收录规则没变。", JournalStore.messages(db).first().text)
        assertEquals(edited.copy(name = "跑步距离"), JournalCategories.list(db).last())
        assertEquals(3, JournalHistory.list(db, 0).size)
    }

    @Test fun missingSuccessReplyCanBeCorrectedWithoutRepeatingTheAction() = runBlocking {
        val question = "新建阅读分类"
        JournalPermissions.setAutoApplyDangerous(context, true)
        val reply = JSONObject().put("answer", "阅读分类").put("links", JSONArray())
        var step = 0
        val answer = JournalAgent.ask(context, question, AiConfig(model = "replay-only"), turn = JournalTurn(question, true),
            request = { _, _, body ->
                val input = body.getJSONArray("input")
                fun last() = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                val (name, args) = when (++step) {
                    1 -> "skill" to JSONObject().put("name", "categories")
                    2 -> "search_categories" to JSONObject()
                    3 -> "create_category" to JSONObject().put("name", "阅读").put("description", "读书进度").put("icon_key", "tag")
                    4 -> "answer_journal" to reply.put("action_id", last().getString("action_id"))
                    5 -> {
                        assertTrue(last().getString("error").contains("applied_answer"))
                        assertTrue(JournalHistory.list(db, 0).isEmpty())
                        "answer_journal" to reply.put("applied_answer", "现在可以在「阅读」里查看读书进度。")
                    }
                    else -> throw AssertionError("Unexpected extra call")
                }
                val call = JSONObject().put("type","function_call").put("name",name)
                    .put("call_id","call-$step").put("arguments",args.toString())
                JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
            }, progress = {})
        JournalChatModel().handleAnswer(context, answer)
        assertEquals(5, step)
        assertEquals(1, JournalHistory.list(db, 0).size)
        assertEquals("现在可以在「阅读」里查看读书进度。", JournalStore.messages(db).single().text)
    }

    @Test fun categoryFollowUpEditsAndUndoesEachCategorySeparately() = runBlocking {
        val names = listOf("阅读", "收纳", "训练")
        for (name in names) {
            JournalCategories.save(context, JournalCategories.list(db), null, name, "记录${name}进展。不包含题外话。", "tag").apply(context)
        }
        val before = JournalCategories.list(db)
        val question = "把这些多余的限制都去掉"
        JournalStore.message(context, true, "哪些分类规定了不写题外话？")
        JournalStore.message(context, false, "阅读、收纳和训练。")
        JournalStore.message(context, true, question)
        for (automatic in listOf(false, true)) {
            JournalPermissions.setAutoApplyDangerous(context, automatic)
            val expected = before.toMutableList()
            val turn = JournalTurn(question, automatic)
            turn.runPending { active ->
                val name = names[active.index]
                val index = before.indexOfFirst { it.name == name }
                val target = before[index].copy(description = "记录${name}进展。")
                val historySize = JournalHistory.list(db, 0).size
                var step = if (active.planned) 2 else 0
                val answer = JournalAgent.ask(context, question, AiConfig(model = "replay-only"), turn = active,
                    request = { _, _, body ->
                        val input = body.getJSONArray("input")
                        fun last() = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                        val (tool, args) = when (step++) {
                            0 -> "skill" to JSONObject().put("name","task_planning")
                            1 -> {
                                assertEquals("task_planning",last().getString("name"))
                                JournalTurn.PLAN to parts(*names.map { "去掉${it}的题外话限制" }.toTypedArray(),writes=(1..names.size).toSet())
                            }
                            2 -> "skill" to JSONObject().put("name", "categories")
                            3 -> "search_categories" to JSONObject()
                            4 -> {
                                val rows = last().getJSONArray("categories")
                                val row = rows.getJSONObject(index)
                                assertEquals(name, row.getString("name"))
                                val id = row.getString("category_id")
                                assertTrue(id.startsWith("C"))
                                "update_category" to JSONObject().put("category_id", id).put("description", target.description)
                            }
                            5 -> "answer_journal" to JSONObject().put("task_number", active.index + 1).put("answer", name)
                                .put("applied_answer", "「$name」现在只写「${target.description}」")
                                .put("links", JSONArray()).put("action_id", last().getString("action_id"))
                            else -> throw AssertionError("Unexpected extra model call")
                        }
                        val call = JSONObject().put("type","function_call").put("name",tool)
                            .put("call_id","call-$step").put("arguments",args.toString())
                        JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
                    }, progress = {})
                assertEquals(automatic, answer.autoApplyAllowed)
                val model = JournalChatModel()
                model.handleAnswer(context, answer, autoApplyAtSend = active.autoApplyAtSend)
                assertNull(model.error)
                assertEquals(if (automatic) answer.appliedText else answer.text, JournalStore.messages(db).first().text)
                if (automatic) assertNull(model.confirmation) else {
                    assertEquals(expected, JournalCategories.list(db))
                    requireNotNull(model.confirmation).apply(context)
                }
                expected[index] = target
                assertEquals(expected, JournalCategories.list(db))
                val history = JournalHistory.list(db, 0)
                assertEquals(historySize + 1, history.size)
                assertEquals(setOf(target.id), history.first().scope.categories)
                JournalTurn.Outcome("applied", name)
            }
            assertEquals(names.size, turn.index)
            val history = JournalHistory.list(db, 0)
            for (record in history.take(names.size)) {
                val index = before.indexOfFirst { it.id == record.scope.categories.single() }
                JournalHistory.undo(record, "撤销").apply(context)
                expected[index] = before[index]
                assertEquals(expected, JournalCategories.list(db))
            }
            assertEquals(before, JournalCategories.list(db))
        }
    }

    @Test fun unrelatedCategoryEditsCanProceedButNameCollisionsAndStaleEditsFail() = runBlocking {
        JournalCategories.save(context, JournalCategories.list(db), null, "阅读", "读书进度", "tag").apply(context)
        val before = JournalCategories.list(db)
        suspend fun rename(row: JournalCategory, name: String) =
            JournalCategories.save(context, before, row, name, row.description, row.icon)
        val first = rename(before.first(), "收纳")
        val conflict = rename(before.last(), "收纳")
        val second = rename(before.last(), "书单")
        val stale = rename(before.last(), "阅读笔记")
        first.apply(context)
        assertTrue(runCatching { conflict.apply(context) }.isFailure)
        second.apply(context)
        assertTrue(runCatching { stale.apply(context) }.isFailure)
        assertEquals(listOf("收纳", "书单"), JournalCategories.list(db).map { it.name })
    }

    private fun toolCall(step: Int, tool: Pair<String,JSONObject>): String {
        val call = JSONObject().put("type","function_call").put("name",tool.first)
            .put("call_id","step-$step").put("arguments",tool.second.toString())
        return JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
    }

    @Test fun replanningCannotLosePreparedChangesOrCountALookupAsAWrite() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val question = "提取并关联两次蓝桥项目的记录"
        for ((i,title) in listOf("蓝桥立项","蓝桥验收").withIndex()) {
            JournalStore.put(db,null,at+i,EntryDraft(title),null)
        }
        JournalStore.message(context,true,question)
        val turn = JournalTurn(question,true)
        val steps = mutableListOf<String>()
        val ids = mutableListOf<String>()
        val staged = mutableListOf<JSONObject>()
        var step = 0
        val model = JournalChatModel()
        turn.runPending { active ->
            val answer = JournalAgent.ask(context,question,AiConfig(model="replay-only"),turn=active,
                progress = steps::add, request = { _,_,body ->
                    val input = body.getJSONArray("input")
                    fun last() = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                    fun link(i: Int) = "link_journal_entities" to JSONObject().put("block_id",ids[i]).put("name","蓝桥")
                    fun reply(id: String? = null) = "answer_journal" to JSONObject().put("task_number",active.index+1)
                        .put("answer","查到了记录。").put("links",JSONArray()).put("action_id",id)
                        .put("applied_answer",id?.let { "已关联这次记录。" })
                    val tool = when (++step) {
                        1 -> "search_journal" to JSONObject().put("query","蓝桥").put("order","asc")
                        2 -> {
                            val rows = last().getJSONArray("blocks")
                            repeat(2) { ids.add(rows.getJSONObject(it).getString("id")) }
                            "skill" to JSONObject().put("name","entity_linking")
                        }
                        3 -> "extract_journal_entities" to JSONObject().put("block_id",ids.first())
                        4 -> link(0)
                        5 -> { staged.add(last()); link(1) }
                        6 -> { staged.add(last()); "skill" to JSONObject().put("name","task_planning") }
                        7 -> JournalTurn.PLAN to parts("核查项目","关联验收",writes=setOf(2))
                        8 -> {
                            assertTrue(last().getString("error").contains("prepared_id"))
                            assertFalse(active.planned)
                            JournalTurn.PLAN to parts("关联立项","关联验收",writes=setOf(1,2)).also { plan ->
                                staged.forEachIndexed { i, candidate ->
                                    plan.getJSONArray("tasks").getJSONObject(i).put("prepared_id",candidate.getString("action_id"))
                                }
                            }
                        }
                        9 -> {
                            assertEquals("write",last().getJSONArray("tasks").getJSONObject(0).getString("kind"))
                            assertFalse(active.checkpoint().toString().contains("action_1"))
                            reply()
                        }
                        10 -> {
                            assertTrue(last().getString("error").contains("action_id"))
                            reply(staged.first().getString("action_id"))
                        }
                        11 -> {
                            assertTrue(last().has("error"))
                            assertTrue(JournalStore.pages(db,true).isEmpty())
                            assertTrue(staged.none { it.getString("title") in steps })
                            link(0)
                        }
                        12,16 -> reply(last().getString("action_id"))
                        13 -> {
                            assertEquals(1,JournalHistory.list(db,0).size)
                            assertTrue(input.toString().contains("applied_action"))
                            "skill" to JSONObject().put("name","link_by_name")
                        }
                        14 -> "find_entity_mentions" to JSONObject().put("name","蓝桥")
                        15 -> {
                            val match = last().getJSONArray("candidates").getJSONObject(0)
                            assertEquals(ids.last(),match.getString("block_id"))
                            "link_entity_mentions" to JSONObject().put("lookup_id",last().getString("lookup_id"))
                                .put("match_id",match.getInt("match_id"))
                        }
                        else -> throw AssertionError("Unexpected extra request")
                    }
                    toolCall(step,tool)
                })
            assertTrue(answer.autoApplyAllowed)
            val action = requireNotNull(answer.confirmation).title
            assertFalse(action in steps)
            model.handleAnswer(context,answer,steps.toList(),true)
            assertNull(model.confirmation)
            val receipt = JournalStore.messages(db).first()
            assertEquals(action,receipt.appliedAction)
            assertEquals(1,receipt.steps.count { it == action })
            steps.clear()
            JournalTurn.Outcome("applied",receipt.text,receipt.appliedAction)
        }
        val page = JournalStore.pages(db,true).single()
        assertEquals(2,JournalStore.blocks(db,page=page.id).size)
        assertEquals(2,JournalHistory.list(db,0).size)
        assertEquals(16,step)
    }

    @Test fun anAlreadySatisfiedGoalRequiresToolEvidenceAndDoesNotInventAChange() = runBlocking {
        with(JournalStore) { db.insertPage("p","星图","") }
        JournalStore.put(db,null,at,EntryDraft("星图校验",pages=setOf("p")),null)
        val turn = JournalTurn("关联星图后查数量",true)
        val plan = parts("关联星图","查数量",writes=setOf(1))
        plan.getJSONArray("tasks").getJSONObject(1).put("depends_on",JSONArray().put(1))
        turn.planner {}.execute(plan)
        var step = 0
        val result = JournalAgent.ask(context,turn.question,AiConfig(model="replay-only"),turn=turn,
            progress={},request={ _,_,body ->
                val input = body.getJSONArray("input")
                fun last() = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                val tool = when (++step) {
                    1 -> "skill" to JSONObject().put("name","entity_linking")
                    2 -> "search_journal" to JSONObject().put("query","星图")
                    3 -> "link_journal_entities" to JSONObject().put("name","星图")
                        .put("block_id",last().getJSONArray("blocks").getJSONObject(0).getString("id"))
                    4 -> {
                        assertEquals("already_linked",last().getString("status"))
                        "answer_journal" to JSONObject().put("task_number",1).put("answer","已有此关联。").put("links",JSONArray())
                    }
                    else -> throw AssertionError("Unexpected extra request")
                }
                toolCall(step,tool)
            })
        assertTrue(result.unchanged)
        assertNull(result.confirmation)
        turn.complete(JournalTurn.Outcome("unchanged",result.text))
        assertNull(turn.blockedBy)
        assertFalse(turn.state().toString().contains("applied_action"))
        assertTrue(JournalHistory.list(db,0).isEmpty())
    }

    @Test fun anExistingNameAloneCannotMergeButVerifiedEntityDirectionCan() = runBlocking {
        with(JournalStore) {
            db.insertPage("a","新港","")
            db.insertPage("b","港湾计划","")
        }
        JournalStore.put(db,null,at,EntryDraft("立项",pages=setOf("a")),null)
        val question = "把新港这个项目作为港湾计划的别名"
        val turn = JournalTurn(question,true)
        val pages = mutableMapOf<String,JournalPage>()
        val changes = JournalChangeTools(context,question,emptyMap(),pages) {}
        val policy = JournalWritePolicy(turn,emptyMap(),emptyMap()) { true }
        val tools = policy.guard(journalTools(context,ConversationTime(day),mutableMapOf(),
            mutableMapOf(),pages,changes,turn) {})
        suspend fun find(name: String) = tools.getValue("search_entities").execute(JSONObject().put("query",name))
            .getJSONArray("entities").getJSONObject(0).getString("entity_id")
        val target = find("港湾计划")
        val conflict = runCatching { tools.getValue("create_entity_alias").execute(JSONObject()
            .put("entity_id",target).put("alias","新港")) }.exceptionOrNull()
        assertTrue(conflict?.message.orEmpty().contains("merge_entities"))
        assertTrue(changes.prepared().isEmpty())
        val args = JSONObject().put("from_entity_id","a").put("to_entity_id",target)
        val merge = tools.getValue("merge_entities")
        assertTrue(runCatching { merge.execute(args) }.isFailure)
        assertEquals(2,JournalStore.pages(db,true).size)
        val id = merge.execute(args.put("from_entity_id",find("新港"))).getString("action_id")
        val answer = policy.validate(id,JournalAgent.Answer("港湾计划",emptyList(),confirmation=changes.select(id),
            appliedText="新港已成为港湾计划的别名。"))
        JournalPermissions.setAutoApplyDangerous(context,true)
        JournalChatModel().handleAnswer(context,answer)
        val kept = JournalStore.pages(db,true).single()
        assertEquals("港湾计划",kept.name)
        assertEquals(listOf("新港"),kept.aliases)
        assertEquals(setOf(target),JournalStore.blocks(db).single().pages)
        assertEquals(1,JournalHistory.list(db,0).size)
    }

    @Test fun aLongTurnPreservesTheOriginalRequestAndRealChangesForFollowUps() = runBlocking {
        val prompt = JournalStore.message(context,true,"整理分类，保留未完成的项目")
        val tasks = List(12) { "整理分组 ${it+1}" }
        var plan = ChatPlan(prompt.id,tasks,emptyList())
        JournalPermissions.setAutoApplyDangerous(context,true)
        val proposal = JournalCategories.save(context,JournalCategories.list(db),null,"运动","每周训练","tag")
        JournalChatModel().handleAnswer(context,JournalAgent.Answer("分类",emptyList(),confirmation=proposal,
            autoApplyAllowed=true,appliedText="已新建运动分类。"))
        for (i in tasks.indices) {
            plan = plan.recorded(if (i == 3) ChatPlan.Result.FAILED else ChatPlan.Result.DONE)
            JournalStore.message(context,false,"检查结果 $i",steps=listOf("旧步骤"),plan=plan)
        }
        RecordingDatabase.get(context).close()
        repeat(6) {
            JournalStore.message(context,true,"查看第 ${it+1} 组")
            JournalStore.message(context,false,"查过这组。")
        }
        val question = "上次实际改了哪些？"
        JournalStore.message(context,true,question)
        JournalAgent.ask(context,question,AiConfig(model="replay-only"),progress={},request={ _,_,body ->
            val input = body.getJSONArray("input")
            fun history(index: Int) = JSONObject(input.getJSONObject(index).getString("content")).getJSONObject("history")
            assertEquals("user",input.getJSONObject(0).getString("role"))
            assertEquals(prompt.text,history(0).getString("text"))
            assertEquals("assistant",input.getJSONObject(1).getString("role"))
            assertEquals(proposal.title,history(1).getString("applied_action"))
            val recent = JSONObject(input.getJSONObject(input.length()-1).getString("content"))
            assertEquals(proposal.title,recent.getJSONArray("recent_changes").getJSONObject(0).getString("label"))
            val last = history(1 + tasks.size)
            assertFalse(last.has("applied_action"))
            val unfinished = last.getJSONArray("unfinished_tasks")
            assertEquals(1,unfinished.length())
            assertEquals(tasks[3],unfinished.getJSONObject(0).getString("action"))
            toolCall(1,"answer_journal" to JSONObject().put("answer","新建了运动分类。").put("links",JSONArray()))
        })
        assertEquals(1,JournalHistory.list(db,0).size)
    }

    @Test fun failedDependencySkipsTheModelAndLaterIndependentWorkStillRuns() = runBlocking {
        for (automatic in listOf(false,true)) {
            val turn = JournalTurn("创建分类后归档，再查行程",automatic)
            val plan = parts("建立分类","归档","查行程",writes=setOf(1,2))
            plan.getJSONArray("tasks").getJSONObject(1).put("depends_on",JSONArray().put(1))
            turn.planner {}.execute(plan)
            turn.complete(JournalTurn.Outcome("failed","分类已变化"))
            var calls = 0
            turn.runPending { active ->
                val result = JournalAgent.ask(context,turn.question,AiConfig(model="replay-only"),turn=active,
                    request = { _,_,_ ->
                        assertEquals(2,active.index)
                        toolCall(++calls,"answer_journal" to JSONObject().put("task_number",3)
                            .put("answer","周末出发。").put("links",JSONArray()))
                    }, progress = {})
                assertNull(result.confirmation)
                assertTrue(result.choices.isEmpty())
                if (active.index == 1) assertEquals(appText(R.string.j_dependency_failed,1),result.text)
                JournalTurn.Outcome(if (result.taskFailed) "failed" else "answered",result.text)
            }
            assertEquals(1,calls)
            assertEquals(2,turn.checklist(1)?.failed)
        }
        assertTrue(JournalHistory.list(db,0).isEmpty())
    }

    @Test fun newlyDiscoveredLinksCanRefineOnlyTheCurrentTaskThroughThePlanningSkill() = runBlocking {
        val titles = listOf("林檎讨论原型","林檎发来样稿")
        for ((i,title) in titles.withIndex()) JournalStore.put(db,null,at+i,EntryDraft(title),null)
        val turn = JournalTurn("查昨天的安排，把涉及林檎的日记都关联给她，再记下周五开会",true)
        turn.now = day.plusDays(1)
        val original = listOf("查昨天的安排","关联林檎","记下周五开会")
        turn.planner {}.execute(parts(*original.toTypedArray(),writes=setOf(2,3)))
        turn.complete(JournalTurn.Outcome("answered","昨天有例会。"))
        val refinements = mutableListOf<ChatPlan>()
        var call = 0
        val targets = mutableListOf<String>()
        val answer = JournalAgent.ask(context,turn.question,AiConfig(model="replay-only"),turn=turn,
            onPlan = { refinements.add(requireNotNull(turn.checklist(1))) },progress = {}, request = { _,_,body ->
                val tools = body.getJSONArray("tools")
                val names = List(tools.length()) { tools.getJSONObject(it).getString("name") }
                val input = body.getJSONArray("input")
                fun last() = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                assertEquals(call >= 2,JournalTurn.PLAN in names)
                val (name,args) = when (call++) {
                    0 -> "search_journal" to JSONObject().put("query","林檎").put("order","asc")
                    1 -> {
                        val rows = last().getJSONArray("blocks")
                        assertEquals(titles,List(rows.length()) { rows.getJSONObject(it).getString("title") })
                        for (i in titles.indices) targets.add(rows.getJSONObject(i).getString("id"))
                        "skill" to JSONObject().put("name","task_planning")
                    }
                    2 -> {
                        assertEquals("task_planning",last().getString("name"))
                        JournalTurn.PLAN to parts("原型关联林檎","样稿关联林檎",writes=setOf(1,2))
                    }
                    3 -> {
                        assertEquals("昨天有例会。",last().getJSONArray("tasks").getJSONObject(0).getString("result"))
                        "skill" to JSONObject().put("name","entity_linking")
                    }
                    4 -> "extract_journal_entities" to JSONObject().put("block_id",targets.first())
                    5 -> "link_journal_entities" to JSONObject().put("block_id",targets.first()).put("name","林檎")
                    6 -> "answer_journal" to JSONObject().put("task_number",2).put("answer","原型涉及林檎。")
                        .put("applied_answer","原型日记已关联林檎。").put("links",JSONArray())
                        .put("action_id",last().getString("action_id"))
                    else -> throw AssertionError("Unexpected extra call")
                }
                val item = JSONObject().put("type","function_call").put("name",name)
                    .put("call_id","link-$call").put("arguments",args.toString())
                JSONObject().put("status","completed").put("output",JSONArray().put(item)).toString()
            })
        val plan = refinements.single()
        assertEquals(listOf(original.first(),"原型关联林檎","样稿关联林檎",original.last()),plan.tasks)
        assertEquals(1,plan.done)
        assertTrue(answer.autoApplyAllowed)
        assertTrue(JournalStore.pages(db).isEmpty())
        assertEquals(7,call)
    }

    @Test fun automaticOperationsContinueAfterLinkingTwoEntriesWithoutASeparateDetailLookup() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context, true)
        for ((i,title) in listOf("林檎讨论原型","林檎发来样稿").withIndex()) {
            JournalStore.put(db, null, at + i, EntryDraft(title), null)
        }
        val read = JournalStore.blocks(db).associateBy { it.id }
        val turn = JournalTurn("提取两条日记中的实体并关联，然后记下周五开会", true)
        turn.planner {}.execute(parts("原型关联林檎", "样稿关联林檎", "记下周五开会",writes=setOf(1,2,3)))
        val model = JournalChatModel()
        turn.runPending { active ->
            val actions = JournalChangeTools(context, turn.question, read, emptyMap()) {}
            val policy = JournalWritePolicy(turn, read, emptyMap()) { true }
            val tools = policy.guard(actions.tools(ConversationTime(day)))
            val result = if (active.index < 2) {
                val key = read.keys.elementAt(active.index)
                tools.getValue("extract_journal_entities").execute(JSONObject().put("block_id", key))
                tools.getValue("link_journal_entities").execute(JSONObject().put("block_id", key).put("name", "林檎"))
            } else tools.getValue("create_journal").execute(JSONObject().put("title", "周五开会"))
            val id = result.getString("action_id")
            val next = JournalAgent.Answer("林檎", emptyList(),confirmation=actions.select(id),
                appliedText = if (active.index < 2) "日记已关联林檎。" else "周五的会议也记下了。")
            val checked = policy.validate(id, next)
            assertTrue(checked.autoApplyAllowed)
            model.handleAnswer(context, checked, autoApplyAtSend = active.autoApplyAtSend)
            assertNull(model.error)
            assertNull(model.confirmation)
            assertTrue(model.choices.isEmpty())
            assertEquals(next.appliedText, JournalStore.messages(db).first().text)
            JournalTurn.Outcome("applied", requireNotNull(next.appliedText))
        }
        val entity = JournalStore.pages(db).single()
        assertEquals("林檎", entity.name)
        assertEquals(2, JournalStore.blocks(db).count { entity.id in it.pages })
        assertEquals(3, JournalStore.blocks(db).size)
    }

    private fun summaryCall(sentence: String, vararg numbers: Int): String {
        val args = JSONObject().put("covered_tasks",JSONArray(numbers.toList())).put("summary",sentence)
        val call = JSONObject().put("type","function_call").put("call_id",UUID.randomUUID().toString())
            .put("name","summarize_tasks").put("arguments",args.toString())
        return JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
    }

    @Test fun summaryUsesCompleteCommittedResultsOnlyAndPersistsTheModelResponse() = runBlocking {
        val user = JournalStore.message(context,true,"两份方案预算共多少，更新分类，再处理周报并查询行程")
        val start = ChatPlan(user.id,listOf("查甲方案","查乙方案","添加分类","更新周报","查行程"),emptyList())
        val a = start.recorded(ChatPlan.Result.DONE)
        val b = a.recorded(ChatPlan.Result.DONE)
        val skipped = b.recorded(ChatPlan.Result.SKIPPED)
        val failure = skipped.recorded(ChatPlan.Result.FAILED)
        val final = failure.recorded(ChatPlan.Result.DONE)
        val detail = "详细资料。".repeat(250) + "甲预算 2.5 万元。"
        JournalStore.message(context,false,detail,plan = a)
        JournalStore.message(context,false,"乙预算 3 万元。",plan = b)
        JournalStore.message(context,false,"尚未确认的修改",plan = b.copy(review = true))
        JournalStore.message(context,false,"周报已经变更。",plan = failure)
        val last = JournalStore.message(context,false,"周五去上海。",listOf("source"),listOf("查行程"),final)
        val original = JournalStore.messages(db)
        val model = JournalChatModel()
        model.timeline.refresh(context,JournalStore.changes.value,50)
        val sentence = "两份方案合计预算 5.5 万元，周五去上海，分类已跳过，周报因内容有变未更新。"
        var requests = 0
        model.summarize(context,last) { rows ->
            assertEquals(user.id,model.summarizing)
            JournalAgent.summarizeTasks(AiConfig(model = "gpt-6-luna"),rows) { _,_,body ->
                requests++
                assertEquals("background:summarize_tasks",body.getString("_usage_purpose"))
                val tools = body.getJSONArray("tools")
                assertEquals(1, tools.length())
                assertEquals("summarize_tasks",tools.getJSONObject(0).getString("name"))
                val input = body.getJSONArray("input")
                assertTrue(input.getJSONObject(0).getString("content").contains("禁止添加任何免责声明"))
                val data = JSONObject(input.getJSONObject(1).getString("content"))
                assertEquals(user.text,data.getString("question"))
                val tasks = data.getJSONArray("tasks")
                assertEquals(5,tasks.length())
                assertEquals(detail,tasks.getJSONObject(0).getString("result"))
                assertEquals("乙预算 3 万元。",tasks.getJSONObject(1).getString("result"))
                assertEquals("SKIPPED",tasks.getJSONObject(2).getString("status"))
                assertFalse(tasks.getJSONObject(2).has("result"))
                assertFalse(data.toString().contains("尚未确认的修改"))
                assertEquals("FAILED",tasks.getJSONObject(3).getString("status"))
                assertEquals("周报已经变更。",tasks.getJSONObject(3).getString("result"))
                assertEquals(last.text,tasks.getJSONObject(4).getString("result"))
                summaryCall(sentence,1,2,3,4,5)
            }
        }
        assertEquals(1,requests)
        assertNull(model.summaryError)
        assertNull(model.summarizing)
        RecordingDatabase.get(context).close()
        val saved = JournalStore.messages(db)
        assertEquals(original.drop(1),saved.drop(1))
        assertEquals(last.copy(plan = final.copy(aiSummary = sentence)),saved.first())
        assertEquals(saved,model.timeline.history?.messages)
        model.summarize(context,saved.first()) { throw AssertionError("A completed summary must not be resent") }
        val time = ConversationTime(ZonedDateTime.now().plusMinutes(1))
        val recall = conversationTools(context,time,mutableMapOf()) {}.getValue("search_conversation")
        val recalled = recall.execute(JSONObject().put("message_id",last.id)).getJSONArray("messages").getJSONObject(0)
        assertEquals(sentence,recalled.getString("text"))
        assertEquals(last.text,recalled.getString("task_result"))
        assertEquals("查行程",recalled.getString("task"))
        val followUp = JournalAgent.ask(context,"这两份预算相差多少？",AiConfig(model="replay-only"),
            request = { _,_,body ->
                val input = body.getJSONArray("input")
                val prior = JSONObject(input.getJSONObject(input.length()-2).getString("content")).getJSONObject("history")
                assertEquals(sentence,prior.getString("text"))
                assertEquals(last.text,prior.getString("task_result"))
                val result = JSONObject().put("answer","相差五千元。").put("links",JSONArray())
                val call = JSONObject().put("type","function_call").put("name","answer_journal")
                    .put("call_id","followup").put("arguments",result.toString())
                JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
            }, progress = {})
        assertEquals("相差五千元。",followUp.text)
    }

    @Test fun failedSummaryRetriesWithoutWritingTheTasksAgainOrInventingAFallback() = runBlocking {
        val user = JournalStore.message(context,true,"分别查周一周二的会议时间")
        val a = ChatPlan(user.id,listOf("查周一","查周二"),emptyList()).recorded(ChatPlan.Result.DONE)
        JournalStore.message(context,false,"周一上午十点开会。",plan = a)
        val last = JournalStore.message(context,false,"周二下午三点开会。",plan = a.recorded(ChatPlan.Result.DONE))
        val original = JournalStore.messages(db)
        val model = JournalChatModel()
        model.summarize(context,last) { throw IOException() }
        assertEquals(user.id,model.summaryError)
        assertEquals(original,JournalStore.messages(db))
        val answer = "两场会议分别定在周一上午十点和周二下午三点。"
        for (incomplete in listOf(summaryCall(last.text,2),summaryCall(last.text,1,2))) {
            var requests = 0
            val result = JournalAgent.summarizeTasks(AiConfig(model = "replay-only"),original) { _,_,_ ->
                if (++requests == 1) incomplete else summaryCall(answer,1,2)
            }
            assertEquals(2,requests)
            assertEquals(answer,result)
        }
        model.summarize(context,last) { answer }
        assertNull(model.summaryError)
        assertEquals(original.map { it.id },JournalStore.messages(db).map { it.id })
        assertEquals(answer,JournalStore.messages(db).first().plan?.aiSummary)
    }

    @Test fun absentResultOrChangedHistoryCannotProduceAStaleSummary() = runBlocking {
        val user = JournalStore.message(context,true,"查会议时间和地点")
        val plan = ChatPlan(user.id,listOf("查时间","查地点"),listOf(ChatPlan.Result.DONE,ChatPlan.Result.DONE))
        val last = JournalStore.message(context,false,"会议在一楼。",plan = plan)
        val model = JournalChatModel()
        model.summarize(context,last) { rows ->
            JournalAgent.summarizeTasks(AiConfig(model = "replay-only"),rows) { _,_,_ ->
                throw AssertionError("Incomplete task payload was sent")
            }
        }
        assertEquals(user.id,model.summaryError)
        assertNull(JournalStore.messages(db).first().plan?.aiSummary)
        model.summarize(context,last) {
            JournalStore.clear(context)
            "会议在一楼。"
        }
        assertTrue(JournalStore.messages(db).isEmpty())
    }

    @Test @Config(qualifiers = "zh-rCN")
    fun resumedAutomaticNoteSavesWithoutAnApprovalRequest() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context, true)
        val question = "查昨天的日记，然后记下周五开会"
        val prompt = JournalStore.message(context, true, question)
        val previous = JournalTurn(question, true)
        previous.planner {}.execute(parts("查昨天的日记，", "然后记下周五开会",writes=setOf(2)))
        previous.complete(JournalTurn.Outcome("answered", "ok"))
        val receipt = JournalStore.message(context, false, "昨天有三条日记。", listOf("sample"),
            listOf("查询昨天的日记"), previous.checklist(prompt.id))
        val checkpoint = previous.checkpoint().put("question",prompt.id).put("clarification",0L)
            .put("latest",receipt.id).put("at",receipt.at)
        val model = JournalChatModel(SavedStateHandle(mapOf("pending_turn" to checkpoint.toString())))
        model.timeline.refresh(context, JournalStore.changes.value, 50)
        model.recoverTurn(context)
        assertEquals(1, model.timeline.live?.plan?.done)
        assertEquals(R.string.j_answer_interrupted,model.error)
        model.error = null
        val turn = JournalTurn.resume(question, previous.checkpoint(), true)
        var requests = 0
        val answer = JournalAgent.ask(context, question, AiConfig(model = "replay-only"), turn = turn,
            request = { _, _, body ->
                val (name, args) = when (++requests) {
                    1 -> "skill" to JSONObject().put("name", "journal")
                    2 -> "create_journal" to JSONObject().put("title", "周五开会")
                    3 -> {
                        val input = body.getJSONArray("input")
                        val id = JSONObject(input.getJSONObject(input.length()-1).getString("output")).getString("action_id")
                        "answer_journal" to JSONObject().put("task_number", 2).put("answer", "周五开会")
                            .put("applied_answer", "已记下周五开会。").put("action_id", id).put("links", JSONArray())
                    }
                    else -> error("Unexpected approval")
                }
                val call = JSONObject().put("type", "function_call").put("name", name)
                    .put("call_id", "note-$requests").put("arguments", args.toString())
                JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
            }, progress = {})
        model.handleAnswer(context, answer, autoApplyAtSend = turn.autoApplyAtSend)
        assertNull(model.error)
        assertNull(model.confirmation)
        assertEquals("周五开会", JournalStore.blocks(db).single().title)
        assertEquals("已记下周五开会。", JournalStore.messages(db).first().text)
        assertEquals(1, JournalHistory.list(db, 0).size)
        RecordingDatabase.get(context).close()
        val history = JournalStore.messages(db)
        val groups = chatGroups(history,null)
        assertEquals(2,groups.size)
        assertEquals(listOf(receipt),JournalStore.messages(db,query = "三条日记"))
        assertNull(groups.first().plan?.aiSummary)
        assertEquals(history,model.timeline.history?.messages)
        model.summarize(context,history.first()) { rows ->
            JournalAgent.summarizeTasks(AiConfig(model = "replay-only"),rows) { _,_,body ->
                assertTrue(body.toString().contains("昨天有三条日记。"))
                assertTrue(body.toString().contains("已记下周五开会。"))
                summaryCall("昨天共有三条日记，周五的会议也已记下。",1,2)
            }
        }
        assertEquals("昨天共有三条日记，周五的会议也已记下。",JournalStore.messages(db).first().plan?.aiSummary)
        assertEquals(1,JournalHistory.list(db,0).size)
    }

    @Test fun taskAnswersHaveNoSummaryFieldAndShareThePromptPrefix() = runBlocking {
        val turn = JournalTurn("查周一的安排，再查周二")
        val snapshots = mutableListOf<ChatPlan>()
        val replies = mutableListOf<JournalAgent.Answer>()
        val requests = mutableListOf<JSONObject>()
        val steps = mutableListOf<String>()
        turn.runPending { active ->
            val reply = JournalAgent.ask(context, turn.question, AiConfig(model = "gpt-6-luna"), turn = active,
                onPlan = { snapshots.add(requireNotNull(turn.checklist(4))) },
                progress = { steps.add(it) },
                request = { _, _, body ->
                    requests.add(body)
                    val (name, args) = when (requests.size) {
                        1 -> "skill" to JSONObject().put("name","task_planning")
                        2 -> JournalTurn.PLAN to parts("查周一","查周二")
                        3,4 -> "answer_journal" to JSONObject().put("task_number",active.index + 1)
                            .put("answer", if (active.index == 0) "周一开会。" else "周二出差。")
                            .put("links",JSONArray())
                        else -> error("Unexpected task request")
                    }
                    val call = JSONObject().put("type","function_call").put("call_id","q-${requests.size}")
                        .put("name",name).put("arguments",args.toString())
                    JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
                })
            replies.add(reply)
            JournalTurn.Outcome("answered",reply.text)
        }
        assertEquals(listOf("查周一","查周二"),snapshots.single().tasks)
        assertEquals(listOf("周一开会。","周二出差。"), replies.map { it.text })
        assertFalse(requests.any { it.toString().contains("task_summary") })
        assertEquals(listOf(appText(R.string.j_skill)),steps)
        assertEquals(4,requests.size)
        val canPlan = requests.map { body ->
            val allowed = body.getJSONObject("tool_choice").getJSONArray("tools")
            (0 until allowed.length()).any { allowed.getJSONObject(it).getString("name") == JournalTurn.PLAN }
        }
        assertEquals(listOf(false,true,true,false),canPlan)
        assertEquals(1,requests.map { it.getJSONArray("tools").toString() }.distinct().size)
        val inputs = requests.map { it.getJSONArray("input") }
        assertEquals(1,inputs.map { it.getJSONObject(0).toString() }.distinct().size)
        assertEquals(1,inputs.take(3).map { it.getJSONObject(1).toString() }.distinct().size)
        assertNotEquals(inputs[0].getJSONObject(1).toString(),inputs[3].getJSONObject(1).toString())
    }

    @Test @Config(qualifiers = "zh-rCN")
    fun aPendingOrFailedLastStepNeverPublishesItsSuccessSummary() = runBlocking {
        val request = "检查日记，再创建摄影分类"
        JournalPermissions.setAutoApplyDangerous(context,false)
        val user = JournalStore.message(context,true,request)
        val turn = JournalTurn(request)
        turn.planner {}.execute(parts("检查日记","添加摄影分类",writes=setOf(2)))
        turn.complete(JournalTurn.Outcome("answered","有一篇日记"))
        val first = JournalStore.message(context,false,"有一篇日记",plan=turn.checklist(user.id))
        val saved = turn.checkpoint().put("question",user.id).put("clarification",0L)
            .put("latest",first.id).put("at",first.at)
        val model = JournalChatModel(SavedStateHandle(mapOf("pending_turn" to saved.toString())))
        model.timeline.refresh(context,JournalStore.changes.value,50)
        model.recoverTurn(context)
        model.error = null
        val categories = JournalCategories.list(db)
        val proposal = JournalCategories.save(context,categories,null,"摄影","摄影记录","tag")
        model.handleAnswer(context,JournalAgent.Answer("添加摄影分类",emptyList(),confirmation=proposal,
            appliedText="已添加摄影分类。"))
        val pending = requireNotNull(JournalStore.messages(db).first().plan)
        assertTrue(pending.review)
        assertEquals(1,pending.done)
        assertNull(pending.aiSummary)
        assertNotNull(model.confirmation)
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.onAutomationEnabled(context)
        assertNull(model.confirmation)
        assertEquals(categories,JournalCategories.list(db))
        val failed = pending.recorded(ChatPlan.Result.FAILED)
        val failure = "分类名称重复。"
        val row = JournalStore.message(context,false,failure,plan=failed)
        val final = requireNotNull(JournalStore.messages(db).first().plan)
        assertNull(final.aiSummary)
        assertEquals(1,final.failed)
        assertEquals(failure,row.text)
    }

    @Test fun savingTheLastChangeFinishesTheTurnEvenIfTheSummaryIsOffline() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,false)
        val user = JournalStore.message(context,true,"查日记数量，再创建摄影分类")
        val turn = JournalTurn(user.text)
        turn.planner {}.execute(parts("查数量","新建摄影分类",writes=setOf(2)))
        turn.complete(JournalTurn.Outcome("answered","有一篇日记。"))
        val first = JournalStore.message(context,false,"有一篇日记。",plan=turn.checklist(user.id))
        val saved = turn.checkpoint().put("question",user.id).put("clarification",0L)
            .put("latest",first.id).put("at",first.at)
        val state = SavedStateHandle(mapOf("pending_turn" to saved.toString()))
        val model = JournalChatModel(state)
        model.timeline.refresh(context,JournalStore.changes.value,50)
        model.recoverTurn(context)
        model.error = null
        val proposal = JournalCategories.save(context,JournalCategories.list(db),null,"摄影","摄影记录","tag")
        model.handleAnswer(context,JournalAgent.Answer("摄影分类",emptyList(),confirmation=proposal,
            appliedText="可在摄影分类里查看拍摄记录。"))
        assertNotNull(model.confirmation)
        assertFalse(AiSettings.ready(context))
        model.save(context)
        kotlinx.coroutines.withTimeout(5000) {
            while (model.busy) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                kotlinx.coroutines.delay(5)
            }
        }
        assertNull(model.error)
        assertNull(state.get<String>("pending_turn"))
        assertNull(model.confirmation)
        assertFalse(model.canRetrySave)
        assertEquals(user.id,model.summaryError)
        val last = JournalStore.messages(db).first()
        assertEquals("可在摄影分类里查看拍摄记录。",last.text)
        assertEquals(proposal.title,last.appliedAction)
        assertTrue(requireNotNull(last.plan).finished)
        assertEquals(1,JournalHistory.list(db,0).size)
        val summary = "现有一篇日记，摄影分类也已建好。"
        model.summarize(context,last) { rows ->
            JournalAgent.summarizeTasks(AiConfig(model="replay-only"),rows) { _,_,body ->
                val sent = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
                assertEquals(first.text,sent.getJSONArray("tasks").getJSONObject(0).getString("result"))
                assertEquals(last.text,sent.getJSONArray("tasks").getJSONObject(1).getString("result"))
                assertEquals(proposal.title,sent.getJSONArray("tasks").getJSONObject(1).getString("applied_action"))
                summaryCall(summary,1,2)
            }
        }
        assertEquals(summary,JournalStore.messages(db).first().plan?.aiSummary)
        assertEquals(proposal.title,JournalStore.messages(db).first().appliedAction)
        assertEquals(1,JournalCategories.list(db).count { it.name=="摄影" })
        assertEquals(1,JournalHistory.list(db,0).size)
        assertEquals(3,JournalStore.messages(db).size)
    }

    @Test fun withAutomationOffOnlyExplicitlyRequestedNotesCanSkipConfirmation() = runBlocking {
        val question = "他说「帮我记下地址」，当时说的是哪里？"
        val config = AiConfig(model = "replay-only")
        JournalPermissions.setAutoApplyDangerous(context, false)
        suspend fun submit(offline: Boolean): JournalChatModel {
            var step = 0
            val answer = JournalAgent.ask(context, question, config, turn = JournalTurn(question, false),
                request = { _, _, body ->
                    val (name, args) = when (++step) {
                        1 -> "skill" to JSONObject().put("name", "journal")
                        2 -> "create_journal" to JSONObject().put("title", "地址在书房")
                        3 -> {
                            val input = body.getJSONArray("input")
                            val id = JSONObject(input.getJSONObject(input.length()-1).getString("output")).getString("action_id")
                            "answer_journal" to JSONObject().put("answer", "地址").put("applied_answer", "地址记在书房了。")
                                .put("links", JSONArray()).put("action_id", id)
                        }
                        4 -> {
                            if (offline) throw IOException()
                            "new_note_intent" to JSONObject()
                                .put("task_number", 1).put("decision", "not_requested")
                        }
                        5 -> {
                            val input = body.getJSONArray("input")
                            assertTrue(JSONObject(input.getJSONObject(input.length()-1).getString("output")).has("error"))
                            "answer_journal" to JSONObject().put("answer", "找不到地址")
                                .put("links", JSONArray())
                        }
                        else -> error("Unexpected retry")
                    }
                    val call = JSONObject().put("type", "function_call").put("name", name)
                        .put("call_id", "step-$step").put("arguments", args.toString())
                    JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
                }, progress = {})
            assertEquals(if (offline) 4 else 5, step)
            return JournalChatModel().also { it.handleAnswer(context, answer) }
        }
        assertNull(submit(false).confirmation)
        val failed = submit(true)
        assertEquals("地址在书房", failed.confirmation?.newNoteText)
        assertNull(failed.error)
        assertTrue(JournalStore.blocks(db).isEmpty())
        assertTrue(JournalHistory.list(db, 0).isEmpty())
    }

    @Test fun interruptedFirstWriteAndCorruptTailCannotFreezeTheJournal() = runBlocking {
        val metadata = AtomicFile(File(folder, "1000-${UUID.randomUUID()}.json"))
        metadata.startWrite().use { it.write("partial".toByteArray()) }
        File(folder, "aligned-${UUID.randomUUID()}.state").writeText("{")
        AmbientChunk.finishInterruptedSessions(context)
        AmbientChunk.finishInterruptedSessions(context)
        assertTrue(AmbientChunk.pending(context).isEmpty())
        assertEquals(9000L, AmbientChunk.transcriptionCutoff(context, 9000L))
        assertEquals(setOf("partial", "{"), folder.listFiles()!!.map { it.readText() }.toSet())
    }

    @Test fun activeAndRecoverableAudioStillHoldTheCutoff() = runBlocking {
        assertEquals(9000L, AmbientChunk.transcriptionCutoff(context, 9000L))
        AmbientChunk.create(context, "session", 1000L).use {
            assertTrue(AmbientChunk.pending(context).isEmpty())
            assertEquals(1000L, AmbientChunk.transcriptionCutoff(context, 9000L))
        }
        val id = AmbientChunk.pending(context).single()
        val base = File(folder, "$id.json")
        assertTrue(base.renameTo(File(folder, "$id.json.bak")))
        AmbientChunk.finishInterruptedSessions(context)
        assertTrue(id in AmbientChunk.pending(context))
        assertEquals(1000L, AmbientChunk.transcriptionCutoff(context, 9000L))
    }

    private fun insertPending(id: String, time: Long) {
        db.execSQL("""INSERT INTO ambient_memory(record_key,session_id,started_at,ended_at,text)
            VALUES(?,'session',?,?,'First day still pending')""", arrayOf<Any>(id, time, time + 1000))
    }

    @Test fun aDeferredHeadSurvivesReopeningAndStaysFirst() = runBlocking {
        insertPending("a", at)
        insertPending("b", at + 2000)
        JournalStore.deferSegment(context, "a", "context_length_exceeded", at)
        RecordingDatabase.get(context).close()
        fun ids(now: Long) = JournalStore.pending(db, Long.MAX_VALUE, 10, now).map { it.id }
        assertTrue(ids(at + 29999).isEmpty())
        assertEquals(listOf("a"), ids(at + 30000))
        db.delete("journal_pending", "memory_id=?", arrayOf("a"))
        assertEquals(listOf("b"), ids(at + 30000))
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_retry").simpleQueryForLong())
    }

    @Test fun organizerResumesAtTheSamePassageBeforeAdvancing() = runBlocking {
        insertPending("a", at)
        insertPending("b", at + 2000)
        val config = AiConfig(model = "replay-only")
        val budgets = mutableListOf<Int>()
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, body ->
            budgets.add(body.getInt("max_output_tokens"))
            throw RequestContextLimitException()
        })
        assertEquals(listOf(8192,4096,2048,2048), budgets)
        assertTrue(JournalStore.pending(db,Long.MAX_VALUE,10).isEmpty())
        assertTrue(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,_ -> error("Cannot overtake") })
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, _ ->
            val args = JSONObject().put("events", JSONArray()).put("page_descriptions", JSONArray())
            val call = JSONObject().put("type", "function_call").put("name", "organize_journal")
                .put("call_id", "skip").put("arguments", args.toString())
            JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
        })
        assertEquals("b",JournalStore.pending(db,Long.MAX_VALUE,10).single().id)
        assertEquals("b", db.compileStatement("SELECT group_concat(memory_id) FROM journal_pending").simpleQueryForString())
        assertEquals(2L, db.compileStatement("SELECT count(*) FROM ambient_memory").simpleQueryForLong())
    }

    @Test fun firstSegmentCanShrinkOutputWithoutOptionalHistory() = runBlocking {
        insertPending("first", at)
        val budgets = mutableListOf<Int>()
        assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, AiConfig(model="offline"), {}) { _, _, body ->
            val budget = body.getInt("max_output_tokens")
            budgets.add(budget)
            if (budget > 4096) throw AiHttpException(400,"too long","context_length_exceeded")
            val args = JSONObject().put("events",JSONArray()).put("page_descriptions",JSONArray())
            val call = JSONObject().put("type","function_call").put("name","organize_journal")
                .put("call_id","ok").put("arguments",args.toString())
            JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
        })
        assertEquals(listOf(8192,4096),budgets)
        for (table in listOf("journal_pending","journal_retry","journal_context_limit"))
            assertEquals(0L,db.compileStatement("SELECT count(*) FROM $table").simpleQueryForLong())
    }

    @Test fun onlyIrreducibleLimitsAreDeferred() = runBlocking {
        for (error in listOf(RequestContextLimitException(), OutputLimitException(), AgentRequestLimitException(6),
            AiHttpException(400, "too long", "context_length_exceeded"))) {
            val sizes = mutableListOf<Int>()
            var deferred: Exception? = null
            processSummaryPrefix(4, onSingleLimit = { deferred = it }) { sizes.add(it); throw error }
            assertSame(error, deferred)
            assertEquals(if (error is AgentRequestLimitException) listOf(4,1) else listOf(4,2,1), sizes)
        }
        val network = IOException("offline")
        val failure = runCatching {
            processSummaryPrefix(1, onSingleLimit = { fail("Network errors must propagate") }) { throw network }
        }
        assertSame(network, failure.exceptionOrNull())
    }

    @Test fun summariesWaitForEarlierUnfinishedDays() = runBlocking {
        repeat(2) { JournalStore.saveBlock(context,null,at + it * 86400000L,EntryDraft("day $it"),null) }
        insertPending("a",at)
        val titles = mutableListOf<String>()
        suspend fun run() = JournalAgent.finishDueDays(context,{},day.plusDays(2)) { _,blocks ->
            blocks.single().title.also(titles::add)
        }
        assertTrue(run())
        assertTrue(titles.isEmpty())
        db.delete("journal_pending","memory_id=?",arrayOf("a"))
        assertTrue(run())
        assertTrue(run())
        assertEquals(listOf("day 0","day 1"),titles)
    }

    @Test fun audioProcessingStopsAtFirstUnfinishedChunk() = runBlocking {
        for (throws in listOf(false,true)) {
            val seen = mutableListOf<String>()
            assertFalse(com.locusable.admh.capture.drainAmbientChunks(listOf("a","b","c"),process = {
                seen.add(it)
                if (it=="b" && throws) throw IOException("busy")
                it!="b"
            }))
            assertEquals(listOf("a","b"),seen)
        }
    }

    @Test fun titleUniquenessIsIndependentOfSearchPagination() = runBlocking {
        val id = JournalStore.saveBlock(context, null, at, EntryDraft("Work"), null)
        val row = JournalStore.blocks(db, id = id).single()
        assertTrue(JournalStore.hasUniqueTitle(db, row))
        JournalStore.saveBlock(context, null, at - 86400000L, EntryDraft("WORK"), null)
        assertFalse(JournalStore.hasUniqueTitle(db, row))
        val accent = JournalStore.saveBlock(context, null, at, EntryDraft("Résumé"), null)
        JournalStore.saveBlock(context, null, at, EntryDraft("RÉSUMÉ"), null)
        assertFalse(JournalStore.hasUniqueTitle(db, JournalStore.blocks(db, id = accent).single()))
    }

    @Test fun viewingMigratedSnapshotsKeepsThemLocalAndOutOfDailyProcessing() = runBlocking {
        val date = MemoryDay(day.toLocalDate(), day.zone)
        JournalStore.saveBlock(context, null, at, EntryDraft("Film club"), null)
        db.execSQL("INSERT INTO journal_summary(day_start,day_end,content) VALUES(?,?,?)", arrayOf<Any>(date.start, date.end, "Old bill"))
        db.execSQL("DELETE FROM journal_dirty")
        db.execSQL("DROP TABLE journal_snapshot")
        db.execSQL("DROP TABLE journal_retry")
        db.version = 12
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION, db.version)
        val time = ConversationTime(day.plusDays(1))
        time.selectRange(JSONObject().put("date",date.date.toString()))
        val read = conversationTools(context, time, mutableMapOf()) {}
            .getValue("read_daily_summaries")
        suspend fun summaries() = read.execute(JSONObject()).getJSONArray("summaries")
        assertEquals(0, summaries().length())
        assertEquals("Old bill", db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString())
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_dirty").simpleQueryForLong())
        val saved = requireNotNull(JournalStore.visibleSummary(db, date))
        assertTrue(saved.archived)
        assertEquals("Old bill", saved.content)
        assertTrue(JournalAgent.finishDueDays(context, {}, day.plusDays(1)) { _, _ ->
            error("Viewing an archived summary must not enqueue a model request")
        })
        assertEquals(saved, JournalStore.visibleSummary(db, date))
        assertEquals(0, summaries().length())
    }

    @Test fun categoryMigrationInvalidatesOnlyAffectedSummaries() {
        val file = File(AppStorage.directory(context, "memory"), "journal.db")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            old.createMemoryTables()
            old.execSQL("""CREATE TABLE block(id TEXT PRIMARY KEY NOT NULL,occurred_at INTEGER NOT NULL,
                kind TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,parent_id TEXT REFERENCES block(id) ON DELETE SET NULL,
                value TEXT NOT NULL,unit TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)""")
            old.createJournalRelations()
            old.createBlockLinking()
            old.createJournalAssistant()
            old.execSQL("""INSERT INTO block VALUES
                ('bill',1000,'ledger','Breakfast','Cafe',NULL,'12','USD',0,0),
                ('thing',1001,'item','HDMI adapter','',NULL,'Backpack','',0,0),
                ('other',86400000,'note','Film club','',NULL,'','',0,0)""")
            old.execSQL("""INSERT INTO journal_summary VALUES
                (0,86400000,'Spent $12 at Cafe'),(86400000,172800000,'Film club')""")
            old.execSQL("DELETE FROM journal_dirty")
            old.version = 10
        }
        assertEquals(RecordingDatabase.VERSION, db.version)
        assertTrue(JournalStore.blocks(db, id = "bill").isEmpty())
        assertEquals("Backpack", JournalStore.blocks(db, category = "items").single().body)
        assertEquals("Film club", db.compileStatement("SELECT group_concat(content) FROM journal_summary").simpleQueryForString())
        assertEquals(1000L, db.compileStatement("SELECT min(occurred_at) FROM journal_dirty").simpleQueryForLong())
        assertEquals(0, db.rawQuery("PRAGMA foreign_key_check", null).use { it.count })
    }
}
