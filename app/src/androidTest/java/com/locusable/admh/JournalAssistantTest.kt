package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.domain.memory.MemorySegment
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

    @Test fun reviewRecoversNamedRecipientForRootAndOnlyTheirTopic() = runBlocking {
        val project = fixturePage(context,"原型","请小林查看原型")
        val rows = listOf(MemorySegment("a","s",1000,1200,"小林帮忙看一下原型"),
            MemorySegment("b","s",2100,2300,"下周三一起讨论排期"))
        MemoryStore.saveSegments(context,rows)
        JournalStore.commit(context,rows,listOf(EntryDraft("原型安排","请小林检查",pages=setOf(project),sources=setOf("a","b"))))
        val before = EventReviewStore.snapshot(db,EventReviewStore.next(db))
        val output = JSONObject("""{"events":[{"roots":[0],"title":"原型安排","body":"请小林检查","people":["小林","老王"],
            "topics":[{"title":"检查","body":"请小林检查","sources":[0],"people":[]},
            {"title":"排期","body":"下周三讨论","sources":[1],"people":["小林"]}]}]}""")
        EventReviewStore.commit(context,before,EventReview.tool(before).prepare(output))
        val person = JournalStore.pages(db).single { it.name=="小林" }
        val entries = JournalStore.blocks(db).associateBy { it.title }
        assertEquals(setOf(project,person.id),entries.getValue("原型安排").pages)
        assertTrue(person.id in entries.getValue("检查").pages)
        assertFalse(person.id in entries.getValue("排期").pages)
        assertEquals(2,person.count)
        assertFalse(JournalStore.pages(db,true).any { it.name=="老王" })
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
        val search = journalSearchTools(context,time,mutableMapOf(),mutableMapOf()) {}.getValue("search_pages")
        suspend fun firstHit() = search.execute(JSONObject().put("query","小林")).getJSONArray("pages").getJSONObject(0)
        assertFalse(firstHit().getBoolean("exact_name_or_alias"))
        val extract = tools.getValue("extract_journal_entities")
        assertTrue(runCatching { extract.execute(JSONObject().put("block_id","unread")) }.isFailure)
        val info = extract.execute(JSONObject().put("block_id",id))
        assertEquals(source.text,info.getJSONArray("sources").getJSONObject(0).getString("text"))
        assertEquals("原型",info.getJSONArray("linked").getJSONObject(0).getString("name"))
        fun args(name: String) = JSONObject().put("block_ids",JSONArray().put(id))
            .put("entities",JSONArray().put(JSONObject().put("name",name)))
        val link = tools.getValue("link_journal_entities")
        assertTrue(runCatching { link.execute(args("老王")) }.isFailure)
        val plan = link.execute(args("小林"))
        assertEquals(original,block(id))
        assertEquals(1,JournalStore.pages(db,true).size)
        requireNotNull(action.select(plan.getString("confirmation_id"))).apply(context)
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
        requireNotNull(reuse.select(aliasPlan.getString("confirmation_id"))).apply(context)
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
        db.execSQL("INSERT INTO journal_summary VALUES(0,86400000,'summary')")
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
                        assertTrue(result.isNull("existing_page"))
                        val rows = result.getJSONArray("candidates")
                        assertEquals(2,rows.length())
                        assertEquals(child,rows.getJSONObject(0).getString("block_id"))
                        assertEquals(row.id,rows.getJSONObject(0).getString("source_id"))
                        assertEquals(rootId,rows.getJSONObject(1).getString("block_id"))
                        "link_entity_mentions" to JSONObject().put("lookup_id",result.getString("lookup_id"))
                            .put("match_ids",JSONArray(listOf(1,2)))
                    }
                    else -> "answer_journal" to JSONObject().put("answer","找到两条相关记录，请确认。")
                        .put("links",JSONArray()).put("proposal","").put("confirmation_id",output().getString("confirmation_id"))
                }
                JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                    .put("type","function_call").put("name",name).put("call_id","call-$turn")
                    .put("arguments",args.toString()))).toString()
            },progress={})
        assertEquals(4,turn)
        assertTrue(answer.proposal.isEmpty())
        assertEquals(before,listOf(rootId,child,unrelated).map(::block))
        requireNotNull(answer.confirmation).apply(context)
        val person = JournalStore.pages(db).single { it.name=="小林" }
        assertEquals(2,person.count)
        assertEquals(setOf(project,person.id),block(rootId).pages)
        assertEquals(setOf(person.id),block(child).pages)
        assertEquals(before.last(),block(unrelated))
        val repeat = JournalEntityLinks.find(context,"小林",0L to Long.MAX_VALUE)
        assertEquals(2,repeat.linked)
        assertTrue(repeat.candidates.isEmpty())
        db.execSQL("UPDATE block SET title='复核原型',revision=revision+1 WHERE id=?",arrayOf(child))
        undo()
        assertEquals(before[0],block(rootId))
        assertEquals(before[1].copy(title="复核原型",revision=before[1].revision+1),block(child))
        assertEquals(before[2],block(unrelated))
        assertTrue(db.rawQuery("SELECT 1 FROM journal_summary WHERE day_start=0 AND content='summary'",null).use { it.moveToFirst() })
        assertFalse(JournalStore.pages(db,true).any { it.name=="小林" })
    }

    @Test fun entityLookupHonorsAliasRangeExclusionsAndEvidenceAtConfirmation() = runBlocking {
        val person = fixturePage(context,"林澈","")
        db.execSQL("INSERT INTO page_alias VALUES(?,?,?)",arrayOf<Any>(person,"小林",0L))
        val source = MemorySegment("raw","room",1500,1600,"请小林过来核对方案")
        MemoryStore.save(context,source)
        val id = JournalStore.saveBlock(context,null,1500,EntryDraft("讨论",sources=setOf(source.id)),null)
        val excluded = JournalStore.saveBlock(context,null,1300,EntryDraft("排期"),null)
        db.execSQL("UPDATE block SET body='小林参与排期' WHERE id=?",arrayOf(excluded))
        db.execSQL("INSERT INTO block_page VALUES(?,?,'excluded')",arrayOf(excluded,person))
        val found = JournalEntityLinks.find(context,"小林",1000L to 2000L)
        assertEquals(person,found.page?.id)
        assertEquals(1,found.excluded)
        assertEquals(id,found.candidates.single().id)
        assertTrue(JournalEntityLinks.find(context,"林澈",2000L to 4000L).candidates.isEmpty())
        val plan = requireNotNull(JournalEntityLinks.proposeMatches(context,found,found.candidates,""))
        db.execSQL("UPDATE ambient_memory SET text='请老王过来核对方案' WHERE id='raw'")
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
                        1 -> "search_pages" to JSONObject().put("query","林澈")
                        2 -> {
                            val entry = last().getJSONArray("pages").getJSONObject(0)
                            assertTrue(entry.getBoolean("exact_name_or_alias"))
                            operation to JSONObject().put("name",entry.getString("name")).apply {
                                when (operation) {
                                    "rename_page" -> put("new_name","林老师")
                                    "add_page_alias","remove_page_alias" -> put("alias","小林")
                                }
                            }
                        }
                        else -> "answer_journal" to JSONObject().put("answer","请确认。")
                            .put("links",JSONArray()).put("proposal","").put("confirmation_id",last().getString("confirmation_id"))
                    }
                    JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                        .put("type","function_call").put("name",name).put("call_id","call-$step")
                        .put("arguments",args.toString()))).toString()
                },progress={})
            assertTrue(answer.changes.isEmpty() && answer.proposal.isEmpty())
            return requireNotNull(answer.confirmation)
        }
        val add = ask("给林澈增加别名小林","add_page_alias")
        assertTrue(page(person).aliases.isEmpty())
        add.apply(context)
        assertEquals("林澈",page(person).name)
        assertEquals(listOf("小林"),page(person).aliases)
        val rename = ask("把林澈改名为林老师","rename_page")
        assertEquals("林澈",page(person).name)
        rename.apply(context)
        assertEquals("林老师",page(person).name)
        assertEquals(setOf("林澈","小林"),page(person).aliases.toSet())
        assertEquals(original,block(id))
        assertEquals(source.text,MemoryStore.read(db,source.id)?.text)
        undo()
        assertEquals("林澈",page(person).name)
        assertEquals(listOf("小林"),page(person).aliases)
        val model = JournalChatModel()
        fun change(plan: JournalProposal) = JournalAgent.Answer("准备修改",emptyList(),"",null,emptyList(),emptyList(),plan)
        val remove = ask("去掉林澈的别名小林","remove_page_alias")
        model.handleAnswer(context,change(remove))
        assertSame(remove,model.confirmation)
        assertEquals(listOf("小林"),page(person).aliases)
        model.cancelConfirmation()
        assertNull(model.confirmation)
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,change(ask("去掉林澈的别名小林","remove_page_alias")))
        assertNull(model.confirmation)
        assertTrue(page(person).aliases.isEmpty())
        assertEquals(original,block(id))
        undo()
        assertEquals(listOf("小林"),page(person).aliases)
        val deletion = ask("删除林澈这个实体","delete_page")
        JournalPermissions.setAutoApplyDangerous(context,false)
        model.handleAnswer(context,change(deletion),autoApplyAtSend=true)
        assertSame(deletion,model.confirmation)
        assertEquals(original,block(id))
        model.cancelConfirmation()
        JournalPermissions.setAutoApplyDangerous(context,true)
        model.handleAnswer(context,change(deletion))
        assertNull(model.confirmation)
        assertFalse(JournalStore.messages(db,limit=1).single().text.contains("准备修改"))
        assertEquals(original.copy(pages=setOf(project)),block(id))
        assertEquals(listOf(source.id),JournalStore.sourceIds(db,id))
        assertEquals(source.text,MemoryStore.read(db,source.id)?.text)
        assertFalse(JournalStore.pages(db,true).any { it.id==person })
        undo()
        assertEquals(original,block(id))
        assertEquals(listOf("小林"),page(person).aliases)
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

    @Test fun bothModesExposeAllActionsAndOnlyStageToolsUntilTheFinalAnswer() = runBlocking {
        for (enabled in listOf(false,true)) {
            JournalPermissions.setAutoApplyDangerous(context,enabled)
            var turn = 0
            val answer = JournalAgent.ask(context,"将林澈加入自定义词汇",com.locusable.admh.ai.AiConfig(model="replay"),
                request = { _,_,body ->
                    val tools = body.getJSONArray("tools")
                    val names = List(tools.length()) { tools.getJSONObject(it).getString("name") }
                    assertEquals(names.size,names.toSet().size)
                    assertTrue("merge_pages" in names)
                    assertTrue("delete_page" in names)
                    assertTrue("remove_page_alias" in names)
                    assertTrue("add_page_alias" in names)
                    assertTrue("rename_page" in names)
                    fun fields(name: String) = tools.getJSONObject(names.indexOf(name)).getJSONObject("parameters")
                        .getJSONObject("properties")
                    assertTrue(fields("answer_journal").has("changes"))
                    assertEquals(50,fields("correct_page_links").getJSONObject("block_ids").getInt("maxItems"))
                    assertEquals(50,fields("link_journal_entities").getJSONObject("block_ids").getInt("maxItems"))
                    assertEquals(12,fields("reorganize_events").getJSONObject("root_ids").getInt("maxItems"))
                    assertTrue(names.containsAll(listOf("find_entity_mentions","link_entity_mentions",
                        "extract_journal_entities","link_journal_entities",
                        "semantic_journal","semantic_pages","change_vocabulary",
                        "list_changes","undo_changes","correct_page_links","reorganize_events","remember_preference")))
                    val (name,args) = when (turn++) {
                        0 -> "search_vocabulary" to JSONObject().put("query","林澈")
                        1 -> "change_vocabulary" to JSONObject().put("operation","create")
                            .put("vocabulary","custom").put("term","林澈")
                        else -> {
                            val input = body.getJSONArray("input")
                            val staged = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                            assertEquals("prepared",staged.getString("status"))
                            "answer_journal" to JSONObject().put("answer","请确认词条。").put("links",JSONArray())
                                .put("proposal","").put("confirmation_id",staged.getString("confirmation_id"))
                        }
                    }
                    JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                        .put("type","function_call").put("name",name).put("call_id","call-$turn")
                        .put("arguments",args.toString()))).toString()
                },progress={})
            assertEquals(3,turn)
            val model = JournalChatModel()
            model.handleAnswer(context,answer)
            assertNotNull(model.confirmation)
            assertTrue(CustomVocabulary.load(context).isEmpty())
            assertTrue(JournalHistory.list(db,0).isEmpty())
        }
    }

    @Test fun changeToolsOnlyStageProposalsAndUndoRefusesNewerEdits() = runBlocking {
        val actions = JournalChangeTools(context,"记住偏好，优先整理会议",emptyMap(),emptyMap()) {}
        val tools = actions.tools(ConversationTime(ZonedDateTime.now()))
        assertTrue("merge_pages" in tools)
        val proposal = tools.getValue("remember_preference").execute(JSONObject().put("text","优先整理会议")
            .put("revision",0).put("evidence","优先整理会议"))
        assertEquals("",ConversationMemory.read(context).text)
        requireNotNull(actions.select(proposal.getString("confirmation_id"))).apply(context)
        assertEquals("优先整理会议",ConversationMemory.read(context).text)
        assertTrue(ConversationMemory.replace(context,1,"只记录结论"))
        assertTrue(runCatching { undo() }.isFailure)
        assertEquals("只记录结论",ConversationMemory.read(context).text)
        val word = tools.getValue("change_vocabulary").execute(JSONObject().put("vocabulary","custom")
            .put("operation","create").put("term","林澈"))
        assertTrue(CustomVocabulary.load(context).isEmpty())
        requireNotNull(actions.select(word.getString("confirmation_id"))).apply(context)
        assertEquals(listOf("林澈"),CustomVocabulary.load(context))
        undo()
        assertTrue(CustomVocabulary.load(context).isEmpty())
    }

    @Test fun mergingPagesPreservesRawSpeechAndUndoRestoresAliasesAndLinks() = runBlocking {
        val a = fixturePage(context,"林澈","")
        val b = fixturePage(context,"小林","设计组")
        MemoryStore.save(context,MemorySegment("x","session",1000,2000,"小林今天会发方案"))
        val id = JournalStore.saveBlock(context,null,1000,EntryDraft("交付",pages=setOf(b),sources=setOf("x")),null)
        JournalStore.saveBlock(context,null,2000,EntryDraft("排期",pages=setOf(a)),null)
        val plan = JournalOrganization.mergePages(context,page(b),page(a))
        val model = JournalChatModel()
        val answer = JournalAgent.Answer("合并页面",emptyList(),"",null,emptyList(),emptyList(),plan)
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
        JournalOrganization.correctLinks(context,listOf(block(id)),page(b),null,"小林（销售）","销售组").apply(context)
        assertFalse(b in block(id).pages)
        undo()
        assertEquals(setOf(b),block(id).pages)
    }

    @Test fun eventsKeepChildrenAndLinksThroughMergeSplitAndUndo() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context,true)
        val model = JournalChatModel()
        suspend fun submit(plan: JournalProposal) {
            model.handleAnswer(context,JournalAgent.Answer("准备整理",emptyList(),"",null,emptyList(),emptyList(),plan))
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
        val rows = tools.getValue("search_journal").execute(JSONObject().put("page_id",page)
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
