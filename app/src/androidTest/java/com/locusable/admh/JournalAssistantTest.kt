package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.speech.TimedTranscript
import com.locusable.admh.speech.TimedText
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.ToolStep
import com.locusable.admh.ui.memory.JournalChatModel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files
import java.time.ZonedDateTime

@RunWith(AndroidJUnit4::class)
class JournalAssistantTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(),"assistant-").toFile()
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
        override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(root.name,mode)
    }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private fun block(id: String) = JournalStore.blocks(db,id=id).single()
    private fun page(id: String) = JournalStore.pages(db,true).single { it.id==id }
    private suspend fun undo() = JournalHistory.undo(JournalHistory.list(db,0).first { !it.undone },"undo").apply(context)

    @After fun clean() {
        RecordingDatabase.get(context).close()
        app.deleteSharedPreferences(root.name)
        root.deleteRecursively()
    }

    private inner class ChatTools(question: String) {
        private val turn = JournalTurn(question,true)
        private val read = mutableMapOf<String,JournalBlock>()
        private val details = mutableMapOf<String,JournalBlock>()
        private val pages = mutableMapOf<String,JournalPage>()
        private val actions = JournalChangeTools(context,question,read,pages) {}
        private val policy = JournalWritePolicy(turn,read,details) { JournalStore.hasUniqueTitle(db,it) }
        private val tools = turn.sources.tools(context,policy.guard(journalTools(context,ConversationTime(ZonedDateTime.now()),
            read,details,pages,actions,turn) {}))

        suspend fun call(name: String, args: JSONObject = JSONObject()): JSONObject {
            val tool = tools.getValue(name)
            JsonSchema.validate(name,tool.schema,args,"args")
            return tool.execute(args)
        }

        suspend fun apply(name: String, args: JSONObject) {
            val id = call(name,args).getString("action_id")
            val answer = policy.validate(id,JournalAgent.Answer(name,emptyList(),confirmation=actions.select(id),
                appliedText="更新了测试记录。"))
            assertTrue(name,answer.autoApplyAllowed)
            val model = JournalChatModel()
            model.handleAnswer(context,answer,autoApplyAtSend=true)
            assertNull(model.error)
            assertNull(model.confirmation)
        }
    }

    @Test fun todoAndSubtopicToolsMutateOnlyTheReadRecordAndUndoIndividually() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val root = JournalStore.saveBlock(context,null,1000,EntryDraft("周会"),null)
        val other = JournalStore.saveBlock(context,null,1100,EntryDraft("讨论"),null)
        JournalStore.saveBlock(context,null,1100,EntryDraft("采购"),other)
        val tools = ChatTools("补充周会的预算议题和发送邮件待办，再逐项修改和删除")
        val parent = tools.call("search_journal",JSONObject().put("query","周会")).getJSONArray("blocks").getJSONObject(0).getString("id")
        val child = JSONObject().put("title","预算").put("parent_id",parent)
        assertTrue(runCatching { tools.call("create_subtopic",child) }.isFailure)
        tools.call("read_journal",JSONObject().put("id",parent))
        tools.apply("create_subtopic",child)
        tools.apply("create_todo",JSONObject().put("title","发邮件").put("body","附预算").put("parent_id",parent))
        suspend fun find(type: String): String {
            val result = tools.call("search_${type}s",JSONObject().put("parent_id",parent))
            assertEquals(1,result.getInt("total"))
            val id = result.getJSONArray("blocks").getJSONObject(0).getString("id")
            assertEquals(parent,tools.call("read_$type",JSONObject().put("id",id)).getString("parent_id"))
            return id
        }
        val topic = find("subtopic")
        val todo = find("todo")
        fun target(id: String) = JSONObject().put("block_id",id)
        assertTrue(runCatching { tools.call("update_journal",target(topic).put("title","跨类型")) }.isFailure)
        assertTrue(runCatching { tools.call("delete_todo",target(topic)) }.isFailure)
        assertTrue(runCatching { tools.call("delete_todo",target(todo).put("block_ids",JSONArray().put(topic))) }.isFailure)
        assertTrue(runCatching { tools.call("create_subtopic",JSONObject().put("title","重复").put("parent_id",topic)) }.isFailure)
        tools.apply("update_subtopic",target(topic).put("body","周五核对"))
        tools.apply("update_todo",target(todo).put("done",true))
        assertEquals(1,tools.call("search_todos",JSONObject().put("done",true)).getInt("total"))
        assertEquals(0,tools.call("search_todos",JSONObject().put("done",false)).getInt("total"))
        val completed = tools.call("read_todo",JSONObject().put("id",todo))
        assertTrue(completed.getBoolean("done"))
        assertEquals("附预算",completed.getString("body"))
        tools.apply("update_todo",target(todo).put("title","发资料").put("done",false))
        val current = JournalStore.blocks(db,parent=root)
        assertEquals("周五核对",current.single { it.title == "预算" }.body)
        assertFalse(current.single { it.title == "发资料" }.done)
        find("todo")
        find("subtopic")
        tools.apply("delete_todo",target(todo))
        tools.apply("delete_subtopic",target(topic))
        assertTrue(JournalStore.blocks(db,parent=root).isEmpty())
        assertEquals("采购",JournalStore.blocks(db,parent=other).single().title)
        undo()
        assertEquals("预算",JournalStore.blocks(db,parent=root).single().title)
        undo()
        assertEquals(current.toSet(),JournalStore.blocks(db,parent=root).toSet())
        undo()
        assertTrue(JournalStore.blocks(db,parent=root).single { it.title == "发邮件" }.done)
        undo()
        assertFalse(JournalStore.blocks(db,parent=root).single { it.title == "发邮件" }.done)
        repeat(3) { undo() }
        assertTrue(JournalStore.blocks(db,parent=root).isEmpty())
    }

    @Test fun standaloneEntitySupportsDescriptionAliasChangesAndUndo() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val tools = ChatTools("新增实体青石，修改描述和别名，最后删除青石")
        val create = JSONObject().put("name","青石").put("description","小组")
        tools.apply("create_entity",create)
        assertTrue(runCatching { tools.call("create_entity",create) }.isFailure)
        suspend fun find(name: String) = tools.call("search_entities",JSONObject().put("query",name))
            .getJSONArray("entities").getJSONObject(0).getString("entity_id")
        val id = find("青石")
        fun target() = JSONObject().put("entity_id",id)
        suspend fun read() = tools.call("read_entity",target())
        assertEquals(0,read().getInt("entry_count"))
        tools.apply("update_entity",target().put("description","摄影小组"))
        assertEquals("摄影小组",read().getString("description"))
        assertEquals(id,find("青石"))
        tools.apply("create_entity_alias",target().put("alias","石组"))
        assertEquals(id,find("石组"))
        tools.apply("update_entity_alias",target().put("alias","石组").put("new_alias","石社"))
        assertEquals(id,find("石社"))
        assertTrue(runCatching { tools.call("create_entity",JSONObject().put("name","石社")) }.isFailure)
        tools.apply("delete_entity",target())
        assertTrue(JournalStore.pages(db,true).isEmpty())
        undo()
        assertEquals("石社",read().getJSONArray("aliases").getString(0))
        repeat(3) { undo() }
        assertEquals("小组",read().getString("description"))
        undo()
        assertTrue(JournalStore.pages(db,true).isEmpty())
        assertTrue(JournalStore.blocks(db).isEmpty())
    }

    @Test fun chatCorrectsOnlyRequestedFragmentsAndUndoRestoresTheEntry() = runBlocking {
        val row = MemorySegment("speech","session",1000,1500,"周三用飞书文档核对预算")
        MemoryStore.save(context,row)
        JournalStore.commit(context,listOf(row),listOf(
            EntryDraft("周会","预算讨论",sources=setOf(row.id)),
            EntryDraft("检查飞书文档","周三用飞书文档核对预算。\n保留备注。",sources=setOf(row.id),parentIndex=0)))
        val rootId = JournalStore.blocks(db,rootsOnly=true).single().id
        val rootBlock = block(rootId)
        val child = JournalStore.blocks(db,parent=rootId).single()
        db.execSQL("INSERT INTO journal_summary(day_start,day_end,content) VALUES(0,86400000,'summary')")
        var step = 0
        val question = "把周会议题标题和正文中的飞书文档改为飞书表格"
        val answer = JournalAgent.ask(context,question,com.locusable.admh.ai.AiConfig(model="gpt-6-luna"),
            request = { _,_,body ->
                val input = body.getJSONArray("input")
                val (name,args) = when (step++) {
                    0 -> "search_journal" to JSONObject().put("query","飞书文档")
                    1 -> "skill" to JSONObject().put("name","subtopics")
                    2 -> "read_subtopic" to JSONObject().put("id",fixtureCode(context,JournalId.BLOCK,child.id))
                    3 -> {
                        val entry = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                        assertEquals(child.body,entry.getString("body"))
                        val edits = JSONArray(listOf("title","body").map { field ->
                            JSONObject().put("field",field).put("before","飞书文档").put("after","飞书表格")
                        })
                        "update_subtopic" to JSONObject().put("block_id",entry.getString("id")).put("replacements",edits)
                    }
                    else -> {
                        val action = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                        "answer_journal" to JSONObject().put("answer","修改两处名称")
                            .put("applied_answer","标题和正文里的「飞书文档」都改成了「飞书表格」。")
                            .put("links",JSONArray()).put("action_id",action.getString("action_id"))
                    }
                }
                JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                    .put("type","function_call").put("name",name).put("call_id","step-$step")
                    .put("arguments",args.toString()))).toString()
            },progress={})
        val model = JournalChatModel()
        model.handleAnswer(context,answer,autoApplyAtSend=false)
        assertEquals(child,block(child.id))
        assertEquals(2,model.confirmation?.change?.replacements?.size)
        model.cancelConfirmation(context)
        assertEquals(child,block(child.id))
        assertEquals(answer.text,JournalStore.messages(db).first().text)
        JournalPermissions.setAutoApplyDangerous(context, true)
        model.handleAnswer(context, answer, autoApplyAtSend = false)
        assertFalse(answer.autoApplyAllowed)
        assertEquals(child, block(child.id))
        assertNull(model.confirmation)
        assertEquals(R.string.j_auto_apply_changed, model.error)
        JournalPermissions.setAutoApplyDangerous(context, false)
        model.handleAnswer(context, answer, autoApplyAtSend = false)
        assertNotNull(model.confirmation)
        val preview = JournalStore.messages(db).first()
        assertEquals(answer.text,preview.text)
        model.save(context)
        kotlinx.coroutines.withTimeout(5000) { while (model.busy) kotlinx.coroutines.delay(10) }
        assertNull(model.error)
        assertNull(model.confirmation)
        assertEquals(preview.id,JournalStore.messages(db).first().id)
        assertEquals(answer.appliedText,JournalStore.messages(db).first().text)
        assertTrue(JournalStore.messages(db).first().steps.any { it.contains("飞书文档 → 飞书表格") })
        assertEquals(child.copy(title="检查飞书表格",body="周三用飞书表格核对预算。\n保留备注。",
            revision=child.revision+1),block(child.id))
        assertEquals(rootBlock,block(rootId))
        assertEquals(row.text,MemoryStore.read(db,row.id)?.text)
        assertEquals(listOf(row.id),JournalStore.sourceIds(db,child.id))
        assertEquals(listOf(child.id),JournalStore.messages(db).first().links)
        assertEquals(0,db.rawQuery("SELECT * FROM journal_summary",null).use { it.count })
        assertEquals(1,JournalHistory.list(db,0).size)
        undo()
        assertEquals(child,block(child.id))
    }

    @Test fun undoOnlyRemovesInlinePagesCreatedByTheEdit() = runBlocking {
        val id = JournalStore.saveBlock(context,null,1000,EntryDraft("资料","[[飞书文档]]"),null)
        val original = block(id)
        val before = JournalStore.pages(db,true)
        JournalStore.applyChange(context,JournalChange.replace(original,
            listOf(JournalReplacement("body","文档","表格"))))
        assertNotNull(JournalStore.entityCatalog(db).exact("飞书表格"))
        undo()
        assertEquals(original,block(id))
        assertEquals(before,JournalStore.pages(db,true))
    }

    @Test fun staleCorrectionPreservesTaskState() = runBlocking {
        val note = JournalStore.saveBlock(context,null,1000,EntryDraft("周一","原型"),null)
        val todo = JournalStore.saveBlock(context,null,1100,EntryDraft("安排","原型","todo"),note)
        val before = block(note)
        val edit = JournalReplacement("body","原型","样稿")
        val plan = JournalChange.replace(block(todo),listOf(edit))
        JournalStore.complete(context,block(todo))
        assertTrue(runCatching { JournalStore.applyChange(context,plan) }.isFailure)
        assertEquals(before,block(note))
        assertTrue(JournalHistory.list(db,0).isEmpty())
        val done = block(todo)
        JournalStore.applyChange(context,JournalChange.replace(done,listOf(edit)))
        assertEquals(done.copy(body="样稿",revision=done.revision+1),block(todo))
    }

    @Test fun namedEntitiesAreProposedOnlyForReadEntriesAndUndoPreservesTheProject() = runBlocking {
        val project = fixturePage(context,"原型","请小林查看原型")
        val source = MemorySegment("x","room",1000,1200,"小林帮忙看一下原型")
        MemoryStore.save(context,source)
        JournalStore.commit(context,listOf(source),listOf(EntryDraft("检查原型",pages=setOf(project),sources=setOf("x"))))
        val original = JournalStore.blocks(db).single()
        val id = original.id
        fun actions() = JournalChangeTools(context,"提取并关联这条日记中的实体",mapOf(id to block(id)),emptyMap()) {}
        val time = ConversationTime(ZonedDateTime.now())
        val action = actions()
        val tools = action.tools(time)
        val search = journalSearchTools(context,time,mutableMapOf(),mutableMapOf()) {}.getValue("search_entities")
        suspend fun firstHit() = search.execute(JSONObject().put("query","小林")).getJSONArray("entities").getJSONObject(0)
        assertFalse(firstHit().getBoolean("exact_name_or_alias"))
        val extract = tools.getValue("extract_journal_entities")
        assertTrue(runCatching { extract.execute(JSONObject().put("block_id","unread")) }.isFailure)
        val info = extract.execute(JSONObject().put("block_id",id))
        assertEquals(source.text,info.getJSONArray("sources").getJSONObject(0).getString("text"))
        assertEquals("原型",info.getJSONArray("linked").getJSONObject(0).getString("name"))
        fun args(name: String) = JSONObject().put("block_id",id).put("name",name)
        val link = tools.getValue("link_journal_entities")
        assertTrue(runCatching { link.execute(args("老王")) }.isFailure)
        val plan = link.execute(args("小林"))
        assertEquals(original,block(id))
        assertEquals(1,JournalStore.pages(db,true).size)
        val linkPlan = requireNotNull(action.select(plan.getString("action_id")))
        val model = JournalChatModel()
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,JournalAgent.Answer("准备关联",emptyList(),confirmation=linkPlan,
            autoApplyAllowed=true,appliedText="「检查原型」也关联到了小林。"))
        assertNull(model.confirmation)
        assertNull(model.error)
        assertEquals("「检查原型」也关联到了小林。",JournalStore.messages(db).first().text)
        assertEquals(setOf("原型","小林"),block(id).pages.map { page(it).name }.toSet())
        assertEquals("already_linked",actions().tools(time).getValue("link_journal_entities").execute(args("小林")).getString("status"))
        undo()
        assertEquals(setOf(project),block(id).pages)
        assertEquals(source.text,MemoryStore.read(db,"x")!!.text)
        assertEquals(1,JournalStore.pages(db,true).size)
        val person = fixturePage(context,"林澈","")
        db.execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,? ,?)",arrayOf<Any>(person,"小林",0L))
        val reuse = actions()
        val aliasPlan = reuse.tools(time).getValue("link_journal_entities").execute(args("林澈"))
        requireNotNull(reuse.select(aliasPlan.getString("action_id"))).apply(context)
        assertEquals(setOf(project,person),block(id).pages)
        assertEquals(2,JournalStore.pages(db,true).size)
        assertTrue(firstHit().getBoolean("exact_name_or_alias"))
        undo()
        assertEquals(listOf("小林"),page(person).aliases)
    }

    @Test fun nameAloneFindsBothJournalAndSourceMentionsWithoutChangingOtherTopics() = runBlocking {
        val project = fixturePage(context,"设计","小林参与了设计")
        val row = MemorySegment("raw","session",1000,1500,"麻烦小 林帮忙检查一下")
        MemoryStore.save(context,row)
        val rootId = JournalStore.saveBlock(context,null,1000,EntryDraft("周会","请小林检查",pages=setOf(project)),null)
        val child = JournalStore.saveBlock(context,null,1200,EntryDraft("核对原型",sources=setOf(row.id)),rootId)
        val unrelated = JournalStore.saveBlock(context,null,1400,EntryDraft("排期",pages=setOf(project)),rootId)
        db.execSQL("INSERT INTO journal_summary(day_start,day_end,content) VALUES(0,86400000,'summary')")
        val before = listOf(rootId,child,unrelated).map(::block)
        var turn = 0
        val answer = JournalAgent.ask(context,"我们增加 小林 的实体和关联",com.locusable.admh.ai.AiConfig(model="replay"),
            request = { _,_,body ->
                val input = body.getJSONArray("input")
                fun output() = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                val (name,args) = when (turn++) {
                    0 -> "skill" to JSONObject().put("name","link_by_name")
                    1 -> {
                        assertTrue(output().getString("content").contains("find_entity_mentions"))
                        "find_entity_mentions" to JSONObject().put("name","小林")
                    }
                    2 -> {
                        val result = output()
                        assertTrue(result.isNull("existing_entity"))
                        val rows = result.getJSONArray("candidates")
                        assertEquals(2,rows.length())
                        assertEquals(fixtureCode(context,JournalId.BLOCK,child),rows.getJSONObject(0).getString("block_id"))
                        assertEquals(fixtureCode(context,JournalId.SOURCE,row.id),rows.getJSONObject(0).getString("source_id"))
                        assertEquals(fixtureCode(context,JournalId.BLOCK,rootId),rows.getJSONObject(1).getString("block_id"))
                        "link_entity_mentions" to JSONObject().put("lookup_id",result.getString("lookup_id"))
                            .put("match_id",1)
                    }
                    else -> "answer_journal" to JSONObject().put("answer","找到小林在议题中的提及。")
                        .put("applied_answer","小林已经关联到这条议题。")
                        .put("links",JSONArray()).put("action_id",output().getString("action_id"))
                }
                JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                    .put("type","function_call").put("name",name).put("call_id","call-$turn")
                    .put("arguments",args.toString()))).toString()
            },progress={})
        assertEquals(4,turn)
        assertEquals(before,listOf(rootId,child,unrelated).map(::block))
        requireNotNull(answer.confirmation).apply(context)
        val remaining = JournalEntityLinks.find(context,"小林",0L to Long.MAX_VALUE)
        assertEquals(rootId,remaining.candidates.single().id)
        requireNotNull(JournalEntityLinks.proposeMatch(context,remaining,remaining.candidates.single(),"")).apply(context)
        val person = JournalStore.pages(db).single { it.name=="小林" }
        assertEquals(2,person.count)
        assertEquals(setOf(project,person.id),block(rootId).pages)
        assertEquals(setOf(person.id),block(child).pages)
        assertEquals(before.last(),block(unrelated))
        val repeat = JournalEntityLinks.find(context,"小林",0L to Long.MAX_VALUE)
        assertEquals(2,repeat.linked)
        assertTrue(repeat.candidates.isEmpty())
        db.execSQL("UPDATE block SET title='复核原型',revision=revision+1 WHERE record_key=?",arrayOf(child))
        undo()
        assertEquals(setOf(person.id),block(child).pages)
        undo()
        assertEquals(before[0],block(rootId))
        assertEquals(before[1].copy(title="复核原型",revision=before[1].revision+1),block(child))
        assertEquals(before[2],block(unrelated))
        assertTrue(db.rawQuery("SELECT 1 FROM journal_summary WHERE day_start=0 AND content='summary'",null).use { it.moveToFirst() })
        assertFalse(JournalStore.pages(db,true).any { it.name=="小林" })
    }

    @Test fun entityLookupHonorsAliasRangeExclusionsAndEvidenceAtConfirmation() = runBlocking {
        val person = fixturePage(context,"林澈","")
        db.execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,?,?)",arrayOf<Any>(person,"小林",0L))
        val source = MemorySegment("raw","room",1500,1600,"请小林过来核对方案")
        MemoryStore.save(context,source)
        val id = JournalStore.saveBlock(context,null,1500,EntryDraft("讨论",sources=setOf(source.id)),null)
        val excluded = JournalStore.saveBlock(context,null,1300,EntryDraft("排期"),null)
        db.execSQL("UPDATE block SET body='小林参与排期' WHERE record_key=?",arrayOf(excluded))
        db.execSQL("INSERT INTO block_page(block_id,page_id,origin) VALUES(?,?,'excluded')",arrayOf(excluded,person))
        val found = JournalEntityLinks.find(context,"小林",1000L to 2000L)
        assertEquals(person,found.page?.id)
        assertEquals(1,found.excluded)
        assertEquals(id,found.candidates.single().id)
        assertTrue(JournalEntityLinks.find(context,"林澈",2000L to 4000L).candidates.isEmpty())
        val plan = requireNotNull(JournalEntityLinks.proposeMatch(context,found,found.candidates.single(),""))
        db.execSQL("UPDATE ambient_memory SET text='请老王过来核对方案' WHERE record_key='raw'")
        assertTrue(runCatching { plan.apply(context) }.isFailure)
        assertTrue(block(id).pages.isEmpty())
        assertTrue(JournalHistory.list(db,0).isEmpty())
    }

    @Test fun chatKeepsAliasesSeparateFromEntityDeletionAndSupportsUndo() = runBlocking {
        val person = fixturePage(context,"林澈","设计师")
        val project = fixturePage(context,"原型","林澈审阅")
        val source = MemorySegment("a","room",1000,1200,"林澈讨论原型")
        MemoryStore.save(context,source)
        val id = JournalStore.saveBlock(context,null,1000,
            EntryDraft("原型审阅","请林澈查看",pages=setOf(person,project),sources=setOf(source.id)),null)
        val original = block(id)
        suspend fun ask(question: String, operation: String): JournalProposal {
            var step = 0
            val answer = JournalAgent.ask(context,question,com.locusable.admh.ai.AiConfig(model="replay"),
                request = { _,_,body ->
                    val input = body.getJSONArray("input")
                    fun last() = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                    val (name,args) = when (step++) {
                        0 -> "skill" to JSONObject().put("name","entity_correction")
                        1 -> "search_entities" to JSONObject().put("query","林澈")
                        2 -> {
                            val entry = last().getJSONArray("entities").getJSONObject(0)
                            assertTrue(entry.getBoolean("exact_name_or_alias"))
                            operation to JSONObject().put("entity_id",entry.getString("entity_id")).apply {
                                when (operation) {
                                    "update_entity" -> put("name","林老师")
                                    "create_entity_alias","delete_entity_alias" -> put("alias","小林")
                                }
                            }
                        }
                        else -> "answer_journal" to JSONObject().put("answer","请确认。")
                            .put("applied_answer","林澈的实体信息已更新。")
                            .put("links",JSONArray()).put("action_id",last().getString("action_id"))
                    }
                    JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                        .put("type","function_call").put("name",name).put("call_id","call-$step")
                        .put("arguments",args.toString()))).toString()
                },progress={})
            return requireNotNull(answer.confirmation)
        }
        val model = JournalChatModel()
        fun change(plan: JournalProposal) = JournalAgent.Answer("准备修改",emptyList(),confirmation=plan,
            autoApplyAllowed=true,appliedText="这次操作保留了原有日记和转写。")
        val add = ask("给林澈增加别名小林","create_entity_alias")
        model.handleAnswer(context,change(add))
        assertSame(add,model.confirmation)
        assertTrue(page(person).aliases.isEmpty())
        model.cancelConfirmation(context)
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,change(add))
        assertNull(model.confirmation)
        assertEquals("林澈",page(person).name)
        assertEquals(listOf("小林"),page(person).aliases)
        val rename = ask("把林澈改名为林老师","update_entity")
        assertEquals("林澈",page(person).name)
        model.handleAnswer(context,change(rename))
        assertNull(model.confirmation)
        assertEquals("林老师",page(person).name)
        assertEquals(setOf("林澈","小林"),page(person).aliases.toSet())
        assertEquals(original,block(id))
        assertEquals(source.text,MemoryStore.read(db,source.id)?.text)
        model.handleAnswer(context,change(JournalHistory.undo(JournalHistory.list(db,0).first(),"撤销")))
        assertNull(model.confirmation)
        assertEquals("林澈",page(person).name)
        assertEquals(listOf("小林"),page(person).aliases)
        JournalPermissions.setAutoApplyDangerous(context,false)
        val remove = ask("去掉林澈的别名小林","delete_entity_alias")
        model.handleAnswer(context,change(remove))
        assertSame(remove,model.confirmation)
        assertEquals(listOf("小林"),page(person).aliases)
        model.cancelConfirmation(context)
        assertNull(model.confirmation)
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,change(ask("去掉林澈的别名小林","delete_entity_alias")))
        assertNull(model.confirmation)
        assertTrue(page(person).aliases.isEmpty())
        assertEquals(original,block(id))
        undo()
        assertEquals(listOf("小林"),page(person).aliases)
        val deletion = ask("删除林澈这个实体","delete_entity")
        JournalPermissions.setAutoApplyDangerous(context,false)
        model.handleAnswer(context,change(deletion),autoApplyAtSend=true)
        assertSame(deletion,model.confirmation)
        assertEquals(original,block(id))
        model.cancelConfirmation(context)
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,change(deletion))
        assertNull(model.confirmation)
        assertEquals(change(deletion).appliedText,JournalStore.messages(db,limit=1).single().text)
        assertEquals(original.copy(pages=setOf(project)),block(id))
        assertEquals(listOf(source.id),JournalStore.sourceIds(db,id))
        assertEquals(source.text,MemoryStore.read(db,source.id)?.text)
        assertFalse(JournalStore.pages(db,true).any { it.id==person })
        undo()
        assertEquals(original,block(id))
        assertEquals(listOf("小林"),page(person).aliases)
    }

    @Test fun singleChatEditsSkipTheDialogAndRejectStaleRevisions() = runBlocking {
        val id = JournalStore.saveBlock(context,null,1000,EntryDraft("初稿","保留正文"),null)
        val model = JournalChatModel()
        val original = block(id)
        val answer = JournalAgent.Answer("更新标题",emptyList(),confirmation=JournalChange(original,"终稿").proposal(),
            autoApplyAllowed=true,appliedText="这条日记现在叫 **终稿**，正文没动。")
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,answer)
        assertNull(model.confirmation)
        assertEquals("终稿",block(id).title)
        assertEquals("保留正文",block(id).body)
        val receipt = JournalStore.messages(db).first()
        assertEquals(answer.appliedText,receipt.text)
        assertEquals(receipt,model.timeline.history?.messages?.first())
        assertTrue(receipt.steps.any { it.contains("初稿 → 终稿") })
        model.handleAnswer(context,answer.copy(confirmation=JournalChange(original,"过期修改").proposal(),appliedText="不应显示的结果"))
        assertEquals(R.string.j_conflict,model.error)
        assertEquals(listOf(receipt),JournalStore.messages(db))
        assertEquals("终稿",block(id).title)
        undo()
        assertEquals("初稿",block(id).title)
    }

    @Test fun renameSwapsNamesAndUndoLeavesLaterMentionsIntact() = runBlocking {
        val person = fixturePage(context,"小林","设计师")
        val other = fixturePage(context,"老周","")
        JournalOrganization.alias(context,page(person),"林澈",false).apply(context)
        JournalOrganization.alias(context,page(other),"周老师",false).apply(context)
        for (taken in listOf("老周","周老师","小林")) {
            assertTrue(runCatching { JournalOrganization.renamePage(context,page(person),taken) }.isFailure)
        }
        val stale = JournalOrganization.renamePage(context,page(person),"林老师")
        JournalOrganization.alias(context,page(other),"林老师",false).apply(context)
        assertTrue(runCatching { stale.apply(context) }.isFailure)
        JournalOrganization.renamePage(context,page(person),"林澈").apply(context)
        assertEquals("林澈",page(person).name)
        assertEquals(listOf("小林"),page(person).aliases)
        val note = JournalStore.saveBlock(context,null,1200,EntryDraft("联系小林"),null)
        assertEquals(setOf(person),block(note).pages)
        assertEquals(note,JournalStore.blocks(db,query="林澈").single().id)
        undo()
        assertEquals("小林",page(person).name)
        assertEquals(listOf("林澈"),page(person).aliases)
        assertEquals(setOf(person),block(note).pages)
        val project = fixturePage(context,"Atlas","")
        JournalOrganization.renamePage(context,page(project),"ATLAS").apply(context)
        assertEquals("ATLAS",page(project).name)
        assertTrue(page(project).aliases.isEmpty())
    }

    @Test fun oneDeletionRequestRemovesBothNamedPagesAndKeepsTheirSharedEntry() = runBlocking {
        val names = listOf("青石桥","南湖书店")
        val ids = names.map { fixturePage(context,it,"") }
        val entry = JournalStore.saveBlock(context,null,1000,EntryDraft("散步",pages=ids.toSet()),null)
        val question = "删除「青石桥」「南湖书店」"
        JournalStore.message(context,true,question)
        JournalPermissions.setAutoApplyDangerous(context,true)
        val turn = JournalTurn(question,autoApplyAtSend=true)
        val model = JournalChatModel()
        val config = com.locusable.admh.ai.AiConfig(model="replay")
        val results = mutableListOf<String>()
        turn.runPending { active ->
            val name = names[active.index]
            var step = if (active.index == 0) 0 else 3
            val answer = JournalAgent.ask(context,question,config,turn=active,request={ _,_,body ->

                val input = body.getJSONArray("input")
                fun last() = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                val (tool,args) = when (step++) {
                    0 -> "skill" to JSONObject().put("name","task_planning")
                    1 -> JournalTurn.PLAN to JSONObject().put("tasks",JSONArray().put(question))
                    2 -> {
                        assertEquals("arguments.tasks",last().getString("field"))
                        JournalTurn.PLAN to JSONObject().put("tasks",JSONArray(names.map {
                            JSONObject().put("action","删除$it").put("kind","write")
                        }))
                    }
                    3 -> {
                        if (active.index == 1) {
                            assertEquals(setOf(ids.last()),block(entry).pages)
                            assertTrue(input.toString().contains("applied"))
                        }
                        "skill" to JSONObject().put("name","entity_correction")
                    }
                    4 -> "search_entities" to JSONObject().put("query",name)
                    5 -> "delete_entity" to JSONObject().put("entity_id",last().getJSONArray("entities").getJSONObject(0).getString("entity_id"))
                    6 -> "answer_journal" to JSONObject().put("task_number",active.index+1).put("answer","删除$name")
                        .put("applied_answer","「$name」已移除，散步的记录保留了。")
                        .put("links",JSONArray()).put("action_id",last().getString("action_id"))
                    else -> error("Unexpected call $step")
                }
                JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                    .put("type","function_call").put("name",tool).put("call_id","step-$step")
                    .put("arguments",args.toString()))).toString()
            },progress={})
            model.handleAnswer(context,answer,autoApplyAtSend=active.autoApplyAtSend)
            assertNull(model.confirmation)
            assertNull(model.error)
            results.add(requireNotNull(answer.appliedText))
            JournalTurn.Outcome("applied",results.last())
        }
        assertTrue(block(entry).pages.isEmpty())
        assertEquals("散步",block(entry).title)
        assertEquals(2,results.size)
        assertFalse(JournalStore.pages(db,true).any { it.id in ids })
        assertEquals(results,JournalStore.messages(db,limit=2).reversed().map { it.text })
    }

    @Test fun oneMessageRenamesThenAddsAnAliasUsingTheUpdatedEntity() = runBlocking {
        val person = fixturePage(context, "小康", "")
        JournalStore.saveBlock(context, null, 1000, EntryDraft("见面", pages = setOf(person)), null)
        val question = "把小康改名为康明，然后给他增加别名小康哥"
        JournalStore.message(context, true, question)
        JournalPermissions.setAutoApplyDangerous(context, true)
        val turn = JournalTurn(question, autoApplyAtSend = true)
        val model = JournalChatModel()
        var call = 0
        turn.runPending { active ->
            val answer = JournalAgent.ask(context, question, com.locusable.admh.ai.AiConfig(model = "replay"),
                turn = active, request = { _, _, body ->

                    val input = body.getJSONArray("input")
                    fun last() = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                    val (name, args) = when (call++) {
                        0 -> "skill" to JSONObject().put("name","task_planning")
                        1 -> JournalTurn.PLAN to JSONObject().put("tasks", JSONArray()
                            .put(JSONObject().put("action","把小康改名为康明").put("kind","write"))
                            .put(JSONObject().put("action","给他增加别名小康哥").put("kind","write")
                                .put("depends_on",JSONArray().put(1))))
                        2, 6 -> {
                            if (active.index == 1) {
                                assertEquals("康明", page(person).name)
                                assertTrue(input.toString().contains("applied"))
                            }
                            "skill" to JSONObject().put("name", "entity_correction")
                        }
                        3, 7 -> "search_entities" to JSONObject().put("query", "小康")
                        4, 8 -> {
                            val current = last().getJSONArray("entities").getJSONObject(0).getString("entity_id")
                            if (active.index == 0) "update_entity" to JSONObject().put("entity_id", current).put("name", "康明")
                            else "create_entity_alias" to JSONObject().put("entity_id", current).put("alias", "小康哥")
                        }
                        5, 9 -> "answer_journal" to JSONObject().put("task_number", active.index + 1)
                            .put("answer","已核对名称").put("links",JSONArray())
                            .put("applied_answer",if (active.index == 0) "现在叫康明。" else "旧称也保留在别名里了。")
                            .put("action_id",last().getString("action_id"))
                        else -> error("Unexpected call $call")
                    }
                    JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                        .put("type","function_call").put("name",name).put("call_id","step-$call")
                        .put("arguments",args.toString()))).toString()
                }, progress = {})
            model.handleAnswer(context, answer, autoApplyAtSend = active.autoApplyAtSend)
            assertNull(model.error)
            assertNull(model.confirmation)
            JournalTurn.Outcome("applied", JournalStore.messages(db,limit=1).single().text)
        }
        assertEquals(10, call)
        assertEquals(setOf("小康","小康哥"), page(person).aliases.toSet())
        assertEquals(1, JournalStore.messages(db).count { it.user })
        undo()
        assertEquals(listOf("小康"), page(person).aliases)
        undo()
        assertEquals("小康", page(person).name)
        assertTrue(page(person).aliases.isEmpty())
    }

    @Test fun entityVocabularyFollowsAllNamesAndUndoWithoutRewritingHistory() = runBlocking {
        suspend fun correct(text: String) = EntityVocabulary.correct(context,
            TimedTranscript(text,listOf(TimedText(text,0,16000)),false)).text
        val source = MemorySegment("past","demo",1000,1500,"林彻")
        MemoryStore.save(context,source)
        HighlightVocabulary.save(context,mapOf("林澈" to "RED"))
        assertEquals("林彻",correct("林彻"))
        val person = JournalStore.write(context) {
            repeat(550) { fixturePage(context,"Project$it","") }
            fixturePage(context,"林澈","")
        }
        assertEquals("Project549 和林 澈",correct("project549 和林 彻"))
        assertEquals("林澈",correct("林彻"))
        JournalOrganization.renamePage(context,page(person),"林老师").apply(context)
        assertEquals("林彻和林老师",correct("林彻和林老诗"))
        JournalOrganization.deletePage(context,page(person)).apply(context)
        assertEquals("林老诗",correct("林老诗"))
        undo()
        assertEquals("林老师",correct("林老诗"))
        JournalStore.write(context) {
            fixturePage(context,"林老狮","")
            fixturePage(context,"北京","")
        }
        assertEquals("林老诗",correct("林老诗"))
        assertEquals(EntityVocabulary.pronunciation("北京"), EntityVocabulary.pronunciation("背景"))
        assertEquals("背景",correct("背景"))
        assertEquals("林彻",MemoryStore.read(db,source.id)?.text)
    }

    @Test fun retiredVocabularyHistoryCannotUndoHighlightsWithTheSameName() = runBlocking {
        val actions = JournalChangeTools(context,"高亮 ADMH",emptyMap(),emptyMap()) {}
        val tools = actions.tools(ConversationTime(ZonedDateTime.now()))
        suspend fun create(name: String) = tools.getValue("create_highlight_word").execute(JSONObject()
            .put("term",name))
        val entry = create("ADMH")
        requireNotNull(actions.select(entry.getString("action_id"))).apply(context)
        assertTrue(runCatching { create("admh") }.isFailure)
        val record = JournalHistory.list(db,0).single()
        val scope = record.scope.copy(vocabulary="custom").encode()
        db.execSQL("UPDATE journal_change SET scope=? WHERE id=?",arrayOf(scope.toString(),record.id))
        tools.getValue("search_changes").execute(JSONObject())
        assertTrue(runCatching {
            tools.getValue("undo_changes").execute(JSONObject().put("change_id",record.id))
        }.isFailure)
        assertTrue(runCatching { undo() }.isFailure)
        assertFalse(JournalHistory.list(db,0).single().undone)
        assertEquals(mapOf("ADMH" to "RED"),HighlightVocabulary.load(context))
    }

    @Test fun customVocabularyCannotBeLoadedBySkillOrToolName() = runBlocking {
        val changes = JournalChangeTools(context,"转写",emptyMap(),emptyMap()) {}
        val definitions = journalTools(context,ConversationTime(ZonedDateTime.now()),mutableMapOf(),
            mutableMapOf(),mutableMapOf(),changes,JournalTurn("转写")) {}
        val catalog = JournalToolCatalog(definitions) {}
        val skill = catalog.tools.getValue("skill")
        assertTrue(runCatching { skill.execute(JSONObject().put("name","vocabulary")) }.isFailure)
        for (name in listOf("search_vocabulary","change_vocabulary")) {
            assertFalse(name in catalog.tools)
            assertFalse(name in JournalToolCatalog.directory)
            assertTrue(runCatching {
                catalog.tools.getValue("load_tools").execute(JSONObject().put("names",JSONArray().put(name)))
            }.isFailure)
        }
        assertEquals(JournalToolRegistry.initial,catalog.available())
    }

    @Test fun bothModesStartWithTheSameToolsAndLoadOnlyTheRequestedSkill() = runBlocking {
        for (enabled in listOf(false,true)) {
            JournalPermissions.setAutoApplyDangerous(context,enabled)
            var turn = 0
            val answer = JournalAgent.ask(context,"将林澈标为红色高亮词",com.locusable.admh.ai.AiConfig(model="replay"),
                turn = JournalTurn("将林澈标为红色高亮词", enabled),
                request = { _,_,body ->

                    val tools = body.getJSONArray("tools")
                    val names = List(tools.length()) { tools.getJSONObject(it).getString("name") }
                    assertEquals(names.size,names.toSet().size)
                    assertTrue("load_tools" in names && "skill" in names)
                    assertTrue("update_entity" !in names && "delete_entity" !in names && "merge_entities" !in names)
                    assertEquals(if (turn == 0) 10 else 15,names.size)
                    assertFalse(JournalTurn.PLAN in names)
                    assertFalse(tools.toString().contains("vocabulary"))
                    assertEquals(turn != 0,"search_highlight_words" in names)
                    assertEquals(turn != 0,"create_highlight_word" in names)
                    if (turn == 2) {
                        val step = ToolStep(tools)
                        for (type in listOf("custom","highlight")) {
                            val old = JSONObject().put("operation","create").put("term","林澈").put("vocabulary",type)
                            assertThrows(IllegalArgumentException::class.java) {
                                step.admit(ToolCall("old","create_highlight_word",old))
                            }
                        }
                    }
                    val fields = tools.getJSONObject(names.indexOf("answer_journal")).getJSONObject("parameters").getJSONObject("properties")
                    assertTrue(fields.has("action_id"))
                    assertFalse(fields.has("changes") || fields.has("proposal") || fields.has("edit_id"))
                    val (name,args) = when (turn++) {
                        0 -> "skill" to JSONObject().put("name","highlight_words")
                        1 -> "search_highlight_words" to JSONObject().put("query","林澈")
                        2 -> "create_highlight_word" to JSONObject()
                            .put("color","RED").put("term","林澈")
                        else -> {
                            val input = body.getJSONArray("input")
                            val staged = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                            assertEquals(setOf("title","action_id"),staged.keys().asSequence().toSet())
                            "answer_journal" to JSONObject().put("answer","请确认词条。").put("links",JSONArray())
                                .put("applied_answer","以后「林澈」会用红色显示。")
                                .put("action_id",staged.getString("action_id"))
                        }
                    }
                    JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                        .put("type","function_call").put("name",name).put("call_id","call-$turn")
                        .put("arguments",args.toString()))).toString()
                },progress={})
            assertEquals(4,turn)
            val model = JournalChatModel()
            model.handleAnswer(context,answer)
            if (enabled) {
                assertNull(model.confirmation)
                assertEquals(mapOf("林澈" to "RED"),HighlightVocabulary.load(context))
                assertEquals("以后「林澈」会用红色显示。",JournalStore.messages(db).first().text)
                val undo = JournalTurn("撤销刚才添加的词条", true)
                val actions = JournalChangeTools(context, undo.question, emptyMap(), emptyMap()) {}
                val policy = JournalWritePolicy(undo, emptyMap(), emptyMap()) { true }
                val tools = policy.guard(actions.tools(ConversationTime(ZonedDateTime.now())))
                val history = tools.getValue("search_changes").execute(JSONObject())
                val change = history.getJSONArray("changes").getJSONObject(0).getLong("change_id")
                val id = tools.getValue("undo_changes").execute(JSONObject().put("change_id", change)).getString("action_id")
                val result = JournalAgent.Answer("撤销", emptyList(),confirmation=actions.select(id),
                    appliedText="已撤销，林澈恢复普通显示。")
                model.handleAnswer(context, policy.validate(id, result))
                assertEquals(result.appliedText,JournalStore.messages(db).first().text)
                assertNull(model.error)
                assertNull(model.confirmation)
                assertTrue(HighlightVocabulary.load(context).isEmpty())
            } else {
                assertSame(answer.confirmation,model.confirmation)
                assertTrue(HighlightVocabulary.load(context).isEmpty())
                assertTrue(JournalHistory.list(db,0).isEmpty())
            }
        }
    }

    @Test fun changeToolsOnlyStageProposalsAndUndoRefusesNewerEdits() = runBlocking {
        val actions = JournalChangeTools(context,"记住偏好，优先整理会议",emptyMap(),emptyMap()) {}
        val tools = actions.tools(ConversationTime(ZonedDateTime.now()))
        assertTrue("merge_entities" in tools)
        val current = tools.getValue("read_preference").execute(JSONObject())
        val proposal = tools.getValue("create_preference").execute(JSONObject().put("text","优先整理会议")
            .put("revision",current.getLong("revision")))
        assertEquals("",ConversationMemory.read(context).text)
        val model = JournalChatModel()
        val plan = requireNotNull(actions.select(proposal.getString("action_id")))
        val answer = JournalAgent.Answer("更新偏好",emptyList(),confirmation=plan,
            autoApplyAllowed=true,appliedText="今后会优先整理会议。")
        model.handleAnswer(context,answer)
        assertSame(plan,model.confirmation)
        assertEquals("",ConversationMemory.read(context).text)
        model.cancelConfirmation(context)
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,answer)
        assertNull(model.confirmation)
        assertEquals("优先整理会议",ConversationMemory.read(context).text)
        assertTrue(ConversationMemory.replace(context,1,"只记录结论"))
        assertTrue(runCatching { undo() }.isFailure)
        assertEquals("只记录结论",ConversationMemory.read(context).text)
        val word = tools.getValue("create_highlight_word").execute(JSONObject()
            .put("term","林澈"))
        assertTrue(HighlightVocabulary.load(context).isEmpty())
        requireNotNull(actions.select(word.getString("action_id"))).apply(context)
        assertEquals(mapOf("林澈" to "RED"),HighlightVocabulary.load(context))
        undo()
        assertTrue(HighlightVocabulary.load(context).isEmpty())
    }

    @Test fun mergingPagesPreservesRawSpeechAndUndoRestoresAliasesAndLinks() = runBlocking {
        val a = fixturePage(context,"林澈","")
        val b = fixturePage(context,"小林","设计组")
        MemoryStore.save(context,MemorySegment("x","session",1000,2000,"小林今天会发方案"))
        val id = JournalStore.saveBlock(context,null,1000,EntryDraft("交付",pages=setOf(b),sources=setOf("x")),null)
        JournalStore.saveBlock(context,null,2000,EntryDraft("排期",pages=setOf(a)),null)
        val plan = JournalOrganization.mergePages(context,page(b),page(a))
        val model = JournalChatModel()
        val answer = JournalAgent.Answer("合并页面",emptyList(),confirmation=plan,appliedText="小林已合并到林澈。")
        model.handleAnswer(context,answer)
        assertSame(plan,model.confirmation)
        assertEquals(setOf(b),block(id).pages)
        requireNotNull(model.confirmation).apply(context)
        assertEquals(setOf(a),block(id).pages)
        assertEquals(listOf("小林"),page(a).aliases)
        assertEquals("小林今天会发方案",MemoryStore.read(db,"x")?.text)
        undo()
        assertEquals(setOf(b),block(id).pages)
        assertTrue(page(a).aliases.isEmpty())
        JournalOrganization.correctLink(context,block(id),page(b),null,"小林（销售）","销售组").apply(context)
        assertFalse(b in block(id).pages)
        undo()
        assertEquals(setOf(b),block(id).pages)
    }

    @Test fun eventsKeepChildrenAndLinksThroughMergeSplitAndUndo() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val model = JournalChatModel()
        suspend fun submit(plan: JournalProposal) {
            model.handleAnswer(context,JournalAgent.Answer("准备整理",emptyList(),confirmation=plan,
                autoApplyAllowed=true,appliedText="会议议题和待办都保留了。"))
            assertNull(model.error)
            assertNull(model.confirmation)
        }
        val a = JournalStore.saveBlock(context,null,1000,EntryDraft("会议上半场"),null)
        val b = JournalStore.saveBlock(context,null,2000,EntryDraft("会议下半场"),null)
        val first = JournalStore.saveBlock(context,null,1200,EntryDraft("报价"),a)
        val second = JournalStore.saveBlock(context,null,2100,EntryDraft("确认排期",kind="todo"),b)
        submit(JournalOrganization.organize(context,listOf(block(a),block(b)),
            listOf(EventGroup("项目会","讨论报价和排期",emptyList(),emptyList()))))
        assertEquals(a,block(second).parent)
        submit(JournalOrganization.organize(context,listOf(block(a)),listOf(
            EventGroup("报价会","",listOf(first),emptyList()),EventGroup("排期会","",listOf(second),emptyList()))))
        assertNotEquals(a,block(second).parent)
        repeat(2) { submit(JournalHistory.undo(JournalHistory.list(db,0).first { !it.undone },"undo")) }
        assertEquals(b,block(second).parent)
        assertEquals("todo",block(second).kind)
        assertEquals("会议上半场",block(a).title)
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun rankingAndPositionRespectFiltersAndStaleVectorsAreIgnored() = runBlocking {
        val page = fixturePage(context,"项目组","")
        val a = JournalStore.saveBlock(context,null,1000,EntryDraft("第一条",pages=setOf(page)),null)
        val b = JournalStore.saveBlock(context,null,2000,EntryDraft("第二条",pages=setOf(page)),null)
        JournalStore.saveBlock(context,null,1500,EntryDraft("另一条",kind="todo"),null)
        val tools = journalSearchTools(context,ConversationTime(ZonedDateTime.now()),mutableMapOf(),mutableMapOf()) {}
        val rows = tools.getValue("search_journal").execute(JSONObject().put("entity_id",page)
            .put("kind","note").put("order","asc").put("position",2)).getJSONArray("blocks")
        assertEquals(1,rows.length())
        assertEquals(b,rows.getJSONObject(0).getString("id"))
        val doc = JournalVectors.pending(context).single { it.id == a }
        val vector = FloatArray(384).apply { this[0]=1f }
        JournalVectors.save(context,doc,vector)
        assertEquals(listOf(a),JournalVectors.rank(db,false,"unrelated",vector,0L to 1500L))
        JournalStore.saveBlock(context,block(a),1000,EntryDraft("更正"),null)
        JournalVectors.save(context,doc,vector)
        assertTrue(JournalVectors.rank(db,false,"unrelated",vector,0L to 1500L).isEmpty())
        assertEquals(listOf(a),JournalVectors.rank(db,false,"更正",null,0L to 1500L))
    }
}
