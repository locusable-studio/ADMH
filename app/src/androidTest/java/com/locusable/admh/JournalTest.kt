package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.ui.memory.JournalApp
import com.locusable.admh.ui.memory.JournalChatModel
import com.locusable.admh.ui.theme.AdmhTheme
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.nio.file.Files

internal fun fixturePage(context: Context, name: String, description: String): String {
    val id = java.util.UUID.randomUUID().toString()
    RecordingDatabase.get(context).writableDatabase.execSQL("INSERT INTO page VALUES(?,?,?,?)",
        arrayOf<Any>(id,name,description,System.currentTimeMillis()))
    return id
}

@RunWith(AndroidJUnit4::class)
class JournalTest {
    @get:Rule val ui = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(),"journal-").toFile()
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = root }

    @After fun cleanup() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    @Test fun summaryToolBuildsMarkdownWithoutFieldLabels() = runBlocking {
        val tool = JournalAgent.summaryTool()
        val result = tool.prepare(JSONObject().put("title", "标题：日记改版")
            .put("abstract", "摘要：确定首页布局。").put("body", "正文：## 设计\n\n保留时间线。"))
        assertEquals("# 日记改版\n\n> 确定首页布局。\n\n## 设计\n\n保留时间线。", result)
        assertTrue(tool.description.isNotBlank())
    }

    @Test fun dailySummaryUpgradeAndLateRecords() = runBlocking {
        val due = java.time.ZonedDateTime.parse("2026-12-16T23:30:00+08:00[Asia/Shanghai]")
        val day = com.locusable.admh.domain.memory.MemoryDay(due.toLocalDate(),due.zone)
        val db = RecordingDatabase.get(context).writableDatabase
        JournalStore.saveBlock(context,null,day.start+5000,EntryDraft("Before",kind="todo"),null)
        val rows = JournalStore.blocks(db)
        assertTrue(JournalStore.summary(context,day,rows,"Early"))
        db.execSQL("INSERT INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(day.start-86400000L,day.start,"Previous"))
        db.version = 1
        db.close()
        val upgraded = RecordingDatabase.get(context).writableDatabase
        // Simulate an upgrade before the cutoff independently of the device date.
        upgraded.upgradeDailySummary(due.minusHours(1))
        fun markers() = JournalStore.markedDays(upgraded,day.date.minusDays(1),day.date.plusDays(1),day.zone)
        assertEquals(CalendarMarker.SUMMARY,markers()[day.date.minusDays(1)])
        assertEquals(CalendarMarker.CONTENT,markers()[day.date])
        assertTrue(JournalAgent.finishDay(context,{},due.minusNanos(1)) { _,_ -> error("Early") })
        assertFalse(JournalAgent.finishDay(context,{},due) { _,_ ->
            JournalStore.saveBlock(context,null,day.end-5000,EntryDraft("During"),null)
            "Final"
        })
        JournalStore.saveBlock(context,null,day.end-1000,EntryDraft("Late"),null)
        JournalStore.complete(context,rows.single())
        assertTrue(JournalAgent.finishDay(context,{},due.plusDays(1)) { _,_ -> error("Duplicate") })
        assertEquals(CalendarMarker.SUMMARY,markers()[day.date])
        assertEquals("Final",upgraded.rawQuery("SELECT content FROM journal_summary WHERE day_start=?",arrayOf(day.start.toString())).use {
            it.moveToFirst()
            it.getString(0)
        })
    }

    @Test fun missedSummaryRunsAfterMidnightWithoutSummarizingToday() = runBlocking {
        val now = java.time.ZonedDateTime.parse("2026-03-08T00:10:00-05:00[America/New_York]")
        val due = com.locusable.admh.application.memory.MemoryProcessingWorker.nextSummary(now)
        assertEquals("23:30",due.toLocalTime().toString())
        assertEquals(due.plusDays(1),com.locusable.admh.application.memory.MemoryProcessingWorker.nextSummary(due))
        JournalStore.saveBlock(context,null,now.minusDays(1).toInstant().toEpochMilli(),EntryDraft("Yesterday"),null)
        JournalStore.saveBlock(context,null,now.toInstant().toEpochMilli(),EntryDraft("Today"),null)
        assertFalse(JournalAgent.finishDay(context,{},now) { _,rows -> rows.single().title.also { assertEquals("Yesterday",it) } })
        assertTrue(JournalAgent.finishDay(context,{},now) { _,_ -> error("Today is not due") })
    }

    @Test fun journalLinksAreStableAcrossEdits() = runBlocking {
        val lin = fixturePage(context,"Lin","Designer")
        val id = JournalStore.saveBlock(context,null,1000,EntryDraft("Discuss [[ADMH]]","with Lin [[admh]]"),null)
        val db = RecordingDatabase.get(context).readableDatabase
        val page = JournalStore.pages(db).single { it.name=="ADMH" }
        assertEquals(setOf(lin,page.id),JournalStore.blocks(db,id=id).single().pages)
        val original = JournalStore.blocks(db,id=id).single()
        JournalStore.saveBlock(context,original,1000,EntryDraft("Updated [[ADMH]]",""),null)
        assertTrue(JournalStore.blocks(db,page=lin).isEmpty())
        assertEquals(id,JournalStore.blocks(db,query="admh").single().id)
        assertTrue(runCatching { JournalStore.saveBlock(context,original,1000,EntryDraft("stale"),null) }.isFailure)
        assertTrue(JournalStore.blocks(db,start=1001).isEmpty())
    }

    @Test fun structuredDetailsAndReferencesPersist() = runBlocking {
        val db = RecordingDatabase.get(context).readableDatabase
        val amount = EntryDraft("Lunch",kind="ledger",value="-19.50",unit="CNY")
        val first = JournalStore.saveBlock(context,null,1000,amount,null)
        val item = EntryDraft("Keys",kind="item",value="Drawer")
        val second = JournalStore.saveBlock(context,null,2000,item,null)
        val reading = EntryDraft("Weight",kind="measurement",value="62.1",unit="kg")
        JournalStore.saveBlock(context,null,3000,reading,null)
        assertEquals("-19.50",JournalStore.blocks(db).single { it.kind == "ledger" }.value)
        assertEquals(second,JournalStore.blocks(db,query="Drawer").single().id)
        assertEquals("kg",JournalStore.blocks(db).single { it.kind == "measurement" }.unit)
        assertFalse(amount.copy(value="1e500").validDetails())
        assertFalse(reading.copy(unit="").validDetails())
        db.execSQL("INSERT INTO block_reference VALUES(?,?)",arrayOf(first,second))
        assertEquals("Keys",JournalStore.related(db,first,false)[second])
        assertEquals("Lunch",JournalStore.related(db,second,true)[first])
        db.execSQL("DELETE FROM block_reference WHERE source=? AND target=?",arrayOf(first,second))
        assertTrue(JournalStore.related(db,second,true).isEmpty())
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun destructiveChangesNeedPermissionAndCurrentRevisions() = runBlocking {
        val isolated=object:ContextWrapper(context) {
            override fun getSharedPreferences(name:String,mode:Int)=super.getSharedPreferences("test-"+root.name,mode)
        }
        val permissions=com.locusable.admh.data.settings.JournalPermissions
        val db=RecordingDatabase.get(context).writableDatabase
        val id=JournalStore.saveBlock(context,null,1000,EntryDraft("Before"),null)
        val old=JournalStore.blocks(db,id=id).single()
        val delete=listOf(JournalChange(old,null))
        try {
            assertFalse(permissions.automatic(isolated))
            assertTrue(runCatching { JournalStore.applyChanges(isolated,delete) }.isFailure)
            permissions.allowDestructive(isolated,true)
            JournalStore.applyChanges(isolated,listOf(JournalChange(old,"After")))
            assertTrue(runCatching { JournalStore.applyChanges(isolated,delete) }.isFailure)
            val current=JournalStore.blocks(db,id=id).single()
            assertEquals("After",current.title)
            JournalStore.applyChanges(isolated,listOf(JournalChange(current,null)))
            assertTrue(JournalStore.blocks(db,id=id).isEmpty())
        } finally { app.deleteSharedPreferences("test-"+root.name) }
    }

    @Test fun unknownVoiceCannotBecomeANamedSpeaker() {
        val voice = com.locusable.admh.speaker.SpeakerMatch("someone","matched",1f)
        val spans = listOf(com.locusable.admh.speaker.SpeakerSpan(0,100,voice))
        val result = com.locusable.admh.speaker.matchForRange(0,100,spans)
        assertNull(result.id)
        assertEquals("unidentified",result.status)
    }

    @Test fun onlySelfCanAppearAsNamedSpeaker() = runBlocking {
        val db=RecordingDatabase.get(context).writableDatabase
        val version=com.locusable.admh.speaker.SpeakerModelStore.VERSION
        db.execSQL("INSERT INTO speaker_profile VALUES('someone','Other','',?,0,0)",arrayOf(version))
        MemoryStore.save(context,MemorySegment("m","s",1,2,"Hello",com.locusable.admh.speaker.SpeakerMatch("someone","matched",1f)))
        val row=checkNotNull(MemoryStore.read(db,"m"))
        assertNull(row.speakerName)
        assertFalse(row.speakerIsSelf)
        assertEquals("unidentified",row.speaker.status)
    }

    @Test fun unreadableConfigurationIsPreservedAndValidConfigurationSurvives() = runBlocking {
        val isolated=object:ContextWrapper(context) { override fun getNoBackupFilesDir()=root }
        val profile=com.locusable.admh.ai.AiProfile.GENERAL
        val settings=com.locusable.admh.ai.AiSettings
        assertTrue(settings.load(isolated).model.isBlank())
        val file=java.io.File(root,profile.fileName)
        val bytes=ByteArray(70) { it.toByte() }
        file.writeBytes(bytes)
        assertTrue(runCatching { settings.load(isolated) }.exceptionOrNull() is javax.crypto.AEADBadTagException)
        settings.archiveUnreadable(isolated,profile)
        assertArrayEquals(bytes,root.listFiles()!!.single { it.extension=="bak" }.readBytes())
        settings.save(isolated,com.locusable.admh.ai.AiConfig(model="test"),profile)
        settings.archiveUnreadable(isolated,profile)
        assertEquals("test",settings.load(isolated).model)
    }

    @Test fun organizedBlocksHaveEvidenceAndOnlyCommitOnce() = runBlocking {
        val page = fixturePage(context,"Project","Prototype")
        val db = RecordingDatabase.get(context).readableDatabase
        val self = com.locusable.admh.speaker.SpeakerStore.SELF_ID
        db.execSQL("INSERT INTO speaker_profile VALUES(?, '我', '', ?, 1, 0)",
            arrayOf(self,com.locusable.admh.speaker.SpeakerModelStore.VERSION))
        val row = MemorySegment("source","session",1000,2000,"I will share the prototype",
            com.locusable.admh.speaker.SpeakerMatch(self,"matched",1f))
        MemoryStore.save(context,row)
        val rows = JournalStore.pending(db,3000,10)
        assertEquals(1,rows.size)
        fun draft(parent: Int) = JSONObject().put("title","Prototype").put("body","Share it")
            .put("kind",if(parent<0) "note" else "todo").put("parent",parent)
            .put("sources",JSONArray().put(row.id)).put("pages",JSONArray().put(page))
        fun parse(second: JSONObject) = JournalAgent.parse(JSONObject().put("blocks",
            JSONArray().put(draft(-1)).put(second)),rows,JournalStore.pages(db))
        assertTrue(runCatching { parse(draft(1)) }.isFailure)
        assertTrue(runCatching { parse(draft(0).put("sources",JSONArray().put("unknown"))) }.isFailure)
        assertEquals("note",parse(draft(0)).last().kind)
        assertEquals("note",parse(draft(0).put("self_commitment","I will send it")).last().kind)
        val drafts = parse(draft(0).put("self_commitment",row.text))
        JournalStore.commit(context,rows,drafts)
        assertTrue(runCatching { JournalStore.commit(context,rows,drafts) }.isFailure)
        assertEquals(2,JournalStore.blocks(db,page=page).size)
        val parent = JournalStore.blocks(db).single { it.kind == "note" }
        val child = JournalStore.blocks(db,parent=parent.id).single()
        assertEquals(row.id,JournalStore.sources(db,child.id).single().id)
        JournalStore.complete(context,child)
        assertTrue(JournalStore.blocks(db).single { it.kind == "todo" }.done)
        assertTrue(JournalStore.pending(db,3000,10).isEmpty())
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun messageStepsAndDeepNestingSurviveReload() = runBlocking {
        val row=MemorySegment("one","a",1000,1200,"Project review")
        MemoryStore.save(context,row)
        val entries = JSONArray()
        for (i in 0..2) entries.put(JSONObject().put("title","Level $i").put("kind","note")
            .put("body","").put("parent",i-1).put("pages",JSONArray()).put("sources",JSONArray().put(row.id)))
        val drafts=JournalAgent.parse(JSONObject().put("blocks",entries),listOf(row),emptyList())
        JournalStore.commit(context,listOf(row),drafts)
        val steps=listOf("Search","Open")
        JournalStore.message(context,false,"Result",steps=steps)
        val db=RecordingDatabase.get(context).readableDatabase
        val blocks=JournalStore.blocks(db,ascending=true)
        assertEquals(blocks[1].id,blocks[2].parent)
        assertEquals(steps,JournalStore.messages(db).single().steps)
        assertEquals(0,db.rawQuery("SELECT name FROM sqlite_master WHERE name IN ('memory_topic','memory_summary','card','harness_session')",null).use { it.count })
    }

    private fun resultResponse(name: String, args: JSONObject): String = JSONObject()
        .put("status", "completed").put("output", JSONArray().put(JSONObject()
            .put("type", "function_call").put("name", name).put("call_id", "test-call")
            .put("arguments", args.toString()))).toString()

    @Test fun organizationBuildsAndReusesOnlyGroundedPages() = runBlocking {
        val config = com.locusable.admh.ai.AiConfig(model="replay-only")
        val requests = mutableListOf<JSONObject>()
        val db = RecordingDatabase.get(context).readableDatabase
        for ((index, text) in listOf("林澈讨论 ADMH", "ADMH 更新了", "再联系林澈").withIndex()) {
            val id = "segment-$index"
            MemoryStore.save(context, MemorySegment(id, "session", 1000L+index, 1100L+index, text))
            JournalAgent.organize(context, 2000, config, {}) { _,_,request ->
                requests.add(request)
                val entry = JSONObject().put("title", text).put("kind", "note").put("body", "").put("parent", -1)
                    .put("sources", JSONArray().put(id)).put("pages", JSONArray())
                    .put("new_pages", JSONArray(listOf("ADMH", "admh", "林澈", "无来源", " ")))
                resultResponse("organize_journal", JSONObject().put("blocks", JSONArray().put(entry)))
            }
        }
        val pages = JournalStore.pages(db)
        assertEquals(mapOf("ADMH" to 2, "林澈" to 2), pages.associate { it.name to it.count })
        assertTrue(JournalStore.pending(db, 2000, 10).isEmpty())
        val before = requests[1]
        val after = requests[2]
        assertEquals(before.getString("instructions"), after.getString("instructions"))
        assertEquals(before.getJSONArray("tools").toString(), after.getJSONArray("tools").toString())
        assertEquals(before.getJSONArray("input").get(0).toString(), after.getJSONArray("input").get(0).toString())
        assertNotEquals(before.getJSONArray("input").get(1).toString(), after.getJSONArray("input").get(1).toString())
        assertTrue(before.getJSONArray("input").getJSONObject(0).getString("content").contains("林澈"))
        assertFalse(before.getJSONArray("input").getJSONObject(0).getString("content").contains("segment-"))
    }

    @Test fun chatKeepsOldTurnsStableAndScopesRoutingToOpenAI() = runBlocking {
        val requests = mutableListOf<JSONObject>()
        val providers = listOf("https://api.openai.com/v1", "https://api.openai.com/v1", "https://api.deepseek.com", "https://example.org/v1")
        for ((i, url) in providers.withIndex()) {
            val question = "第 ${i+1} 次提问"
            JournalStore.message(context, true, question)
            val reply = JournalAgent.ask(context, question, com.locusable.admh.ai.AiConfig(baseUrl=url,model="replay-only"),
                request={ _,_,request ->
                    requests.add(request)
                    resultResponse("answer_journal", JSONObject().put("answer", "答复 $i").put("links", JSONArray()).put("proposal",""))
                }, progress={})
            JournalStore.message(context,false,reply.text)
        }
        assertEquals("admh-answer_journal", requests.first().getString("prompt_cache_key"))
        assertEquals(requests.first().getString("prompt_cache_key"), requests[1].getString("prompt_cache_key"))
        for (request in requests.drop(2)) assertFalse(request.has("prompt_cache_key"))
        for ((i, request) in requests.withIndex()) {
            val input = request.getJSONArray("input")
            assertEquals(i+1, input.length())
            for (j in 0 until i) {
                val old = input.getJSONObject(j)
                assertEquals("user", old.getString("role"))
                assertFalse(JSONObject(old.getString("content")).has("now"))
                assertEquals(requests[j+1].getJSONArray("input").get(j).toString(), old.toString())
            }
            val current = JSONObject(input.getJSONObject(i).getString("content"))
            assertTrue(current.has("now"))
            assertEquals("第 ${i+1} 次提问", current.getString("question"))
        }
    }

    @Test fun agentOrganizesNewTranscriptsIntoExistingPages() = runBlocking {
        val p = fixturePage(context,"Work","Design and prototype")
        repeat(60) { fixturePage(context,"Other $it","") }
        val row = MemorySegment("m1","meeting",100000,101000,"Send the prototype")
        MemoryStore.save(context,row)
        val payload = JSONObject().put("blocks",JSONArray().put(JSONObject().put("title","Prototype")
            .put("kind","todo").put("self_commitment",row.text).put("body","Send the prototype").put("parent",-1)
            .put("sources",JSONArray().put("m1")).put("pages",JSONArray().put(p))))
        val result = JournalAgent.organize(context,200000,com.locusable.admh.ai.AiConfig(model="replay-only"),{}) { _,_,request ->
            assertTrue(request.getString("instructions").contains("区分发言者"))
            val tools = request.getJSONArray("tools")
            for (i in 0 until tools.length()) assertTrue(tools.getJSONObject(i).getString("description").isNotBlank())
            assertTrue(request.toString().contains("Design and prototype"))
            JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                .put("type","function_call").put("name","organize_journal").put("call_id","journal-1")
                .put("arguments",payload.toString()))).toString()
        }
        assertFalse(result)
        val db = RecordingDatabase.get(context).readableDatabase
        val linked = JournalStore.blocks(db,page=p).single()
        assertEquals("note",linked.kind)
        val day = com.locusable.admh.domain.memory.MemoryDay(java.time.LocalDate.ofEpochDay(0),java.time.ZoneOffset.UTC)
        assertTrue(JournalStore.summary(context,day,listOf(linked),"Summary"))
        JournalStore.saveBlock(context,linked,linked.at,EntryDraft("Updated prototype"),null)
        assertFalse(JournalStore.summary(context,day,listOf(linked),"Stale"))
        assertEquals(0,db.rawQuery("SELECT * FROM journal_summary",null).use { it.count })
    }

    @Test fun timeAndRecallToolsUseOriginalTimestamp() = runBlocking {
        val now = java.time.ZonedDateTime.parse("2026-12-16T23:45:00+08:00[Asia/Shanghai]")
        val time = com.locusable.admh.application.memory.ConversationTime(now)
        val at = now.minusDays(2).toInstant().toEpochMilli()
        MemoryStore.save(context,MemorySegment("origin","s",at,at+1000,"半小时后见"))
        val tools = com.locusable.admh.application.memory.conversationTools(context,time,mutableMapOf()) {}
        val resolved = tools.getValue("resolve_datetime").execute(JSONObject().put("source_id","origin").put("minutes",30))
        assertEquals("2026-12-15T00:15+08:00",resolved.getString("resolved"))
        val overview = tools.getValue("memory_overview")
        assertEquals(0,overview.execute(JSONObject().put("time_scope","today")).getJSONObject("sources").getInt("count"))
        assertEquals(1,overview.execute(JSONObject().put("time_scope","recent_days")).getJSONObject("sources").getInt("count"))
    }

    @Test fun chatListsPagesAndFindsEntriesByLocalDateAndPage() = runBlocking {
        val project = fixturePage(context, "ADMH", "随身记录")
        fixturePage(context, "书房", "没有关联记录")
        val day = java.time.LocalDate.of(2026, 12, 16)
        val midnight = day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = JournalStore.saveBlock(context, null, midnight, EntryDraft("确定布局", pages = setOf(project)), null)
        JournalStore.saveBlock(context, null, midnight - 1, EntryDraft("旧记录", pages = setOf(project)), null)
        JournalStore.saveBlock(context, null, midnight + 1, EntryDraft("其他项目"), null)
        val question = "查页面和当天日记"
        JournalStore.message(context, true, question)
        var turn = 0
        val answer = JournalAgent.ask(context, question, com.locusable.admh.ai.AiConfig(model="replay-only"),
            request = { _, _, request ->
                val input = request.getJSONArray("input")
                fun output() = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                val (tool, args) = when (turn++) {
                    0 -> "search_pages" to JSONObject()
                    1 -> {
                        assertEquals(2, output().getInt("total"))
                        assertTrue(output().getJSONArray("pages").toString().contains("书房"))
                        "search_pages" to JSONObject().put("query", "随身")
                    }
                    2 -> {
                        val page = output().getJSONArray("pages").getJSONObject(0)
                        assertEquals(project, page.getString("page_id"))
                        assertEquals(2, page.getInt("entry_count"))
                        "search_journal" to JSONObject()
                    }
                    3 -> {
                        assertEquals(3, output().getJSONArray("blocks").length())
                        "search_journal" to JSONObject().put("date", day.toString()).put("page_id", project)
                    }
                    else -> {
                        val blocks = output().getJSONArray("blocks")
                        assertEquals(1, blocks.length())
                        assertEquals(id, blocks.getJSONObject(0).getString("id"))
                        "answer_journal" to JSONObject().put("answer", "确定布局").put("links", JSONArray().put(id)).put("proposal", "")
                    }
                }
                resultResponse(tool, args).replace("test-call", "test-call-$turn")
            }, progress = {})
        assertEquals(listOf(id), answer.links)
    }

    @Test fun chatRetrievesLinkedBlockWithoutWritingTheProposal() = runBlocking {
        val page=fixturePage(context,"Design","")
        val segment = MemorySegment("evidence-01","s",1000,1010,"林檎，我来发原型")
        MemoryStore.save(context,segment)
        JournalStore.commit(context,listOf(segment),listOf(EntryDraft("Share the prototype",pages=setOf(page),sources=setOf(segment.id))))
        val id=JournalStore.blocks(RecordingDatabase.get(context).readableDatabase).single().id
        val question="What is linked to Design?"
        JournalStore.message(context,true,question)
        var calls=0
        val result=JournalAgent.ask(context,question,com.locusable.admh.ai.AiConfig(model="replay-only"),
            request={ _,_,request ->
                assertTrue(request.getString("instructions").contains("区分发言者"))
                val tools = request.getJSONArray("tools")
                assertEquals(13, tools.length())
                for (i in 0 until tools.length()) assertTrue(tools.getJSONObject(i).getString("description").isNotBlank())
                val first = calls++==0
                if (!first) {
                    assertTrue(request.toString().contains("Share the prototype"))
                    assertTrue(request.toString().contains(segment.id))
                }
                val args = if(first) JSONObject().put("query","Design") else JSONObject()
                    .put("answer","Share the prototype").put("links",JSONArray().put(id)).put("proposal","Draft").put("edit_id",id)
                JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                    .put("type","function_call").put("name",if(first) "search_journal" else "answer_journal")
                    .put("call_id","chat-$calls").put("arguments",args.toString()))).toString()
            },progress={})
        assertEquals(2,calls)
        assertEquals(listOf(id),result.links)
        assertEquals("Draft",result.proposal)
        assertEquals(id,result.target?.id)
        JournalStore.clear(context)
        val db=RecordingDatabase.get(context).readableDatabase
        assertEquals(1,JournalStore.blocks(db).size)
        assertTrue(JournalStore.messages(db).isEmpty())
    }

    @Test fun readAndSearchInCompose() {
        runBlocking { JournalStore.saveBlock(context, null, System.currentTimeMillis(), EntryDraft("Meet [[Lin]]"), null) }
        val model = JournalChatModel()
        ui.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AdmhTheme { JournalApp(false,false,null,{}, {},model) }
            }
        }
        waitFor("Meet Lin")
        ui.onAllNodesWithText("Meet Lin").onLast().performClick()
        waitFor(appText(R.string.j_detail))
        ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
        waitFor(appText(R.string.j_pages))
        ui.onNodeWithContentDescription(appText(R.string.j_search)).performClick()
        ui.onNode(hasSetTextAction()).performTextInput("Meet")
        waitFor("Meet Lin")
    }

    private fun waitFor(text: String) {
        try {
            ui.waitUntil(6000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Missing $text: "+ui.onRoot().printToString(), e)
        }
    }

    @Test fun navigateFromDayToPageAndBack() {
        val model = JournalChatModel()
        runBlocking {
            JournalStore.saveBlock(context,null,System.currentTimeMillis(),EntryDraft("Discuss [[ADMH]]","Prototype"),null)
        }
        ui.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AdmhTheme { JournalApp(false,false,null,{}, {},model) }
            }
        }
        waitFor("Discuss ADMH")
        ui.onNodeWithText(appText(R.string.j_pages)).performClick()
        waitFor("ADMH")
        ui.onNodeWithText("ADMH").performClick()
        waitFor("Discuss ADMH")
        ui.onNodeWithText("Discuss ADMH").performClick()
        waitFor(appText(R.string.j_detail))
        ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
        waitFor("Discuss ADMH")
        ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
        waitFor(appText(R.string.j_pages))
        ui.onNodeWithText(appText(R.string.j_chat)).performClick()
        waitFor(appText(R.string.j_guide))
    }
}
