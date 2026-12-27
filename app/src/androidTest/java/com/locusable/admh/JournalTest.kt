package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.memory.EventPlanner
import com.locusable.admh.application.memory.JournalAgent
import com.locusable.admh.application.memory.JournalChangeTools
import com.locusable.admh.application.memory.ConversationTime
import com.locusable.admh.application.memory.proposal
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

internal fun fixtureCode(context: Context, type: JournalId, id: String) =
    type.codes(RecordingDatabase.get(context).readableDatabase,listOf(id)).getValue(id)

internal fun fixturePage(context: Context, name: String, description: String): String {
    val id = java.util.UUID.randomUUID().toString()
    RecordingDatabase.get(context).writableDatabase.execSQL("INSERT INTO page(record_key,name,description,updated_at) VALUES(?,?,?,?)",
        arrayOf<Any>(id,name,description,System.currentTimeMillis()))
    return id
}

internal fun blockOutput(vararg topics: JSONObject, title: String? = null, root: String? = null,
    overview: String? = null): JSONObject {
    topics.forEach {
        if (!it.has("merge_into")) it.put("merge_into","")
        if (!it.has("related")) it.put("related",JSONArray())
    }
    val event = JSONObject().put("topics",JSONArray(topics.toList())).put("title",title).put("continue_root",root)
        .put("overview",overview)
    return JSONObject().put("events",JSONArray().put(event)).put("page_descriptions",JSONArray())
}

private fun JSONObject.payload(field: String): JSONObject {
    val inputs = getJSONArray("input")
    return (0 until inputs.length()).mapNotNull { i ->
        val text = inputs.getJSONObject(i).optString("content")
        if (text.startsWith("{")) JSONObject(text) else null
    }.first { it.has(field) }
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

    @Test fun entityDatesUseCreationNotUpdatesAndSurviveDeleteUndo() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val now = java.time.ZonedDateTime.parse("2026-12-10T09:00+08:00[Asia/Shanghai]")
        val midnight = now.toLocalDate().atStartOfDay(now.zone).toInstant().toEpochMilli()
        val start = midnight - 86400000L
        val link = JournalStore.saveBlock(context,null,1,EntryDraft("[[青石桥]]"),null)
        val bridge = JournalStore.pages(db).single()
        assertNotNull(bridge.createdAt)
        db.execSQL("UPDATE page SET created_at=?,updated_at=? WHERE record_key=?",
            arrayOf<Any>(start,midnight,bridge.id))
        fun entity() = JournalStore.pages(db).single { it.id == bridge.id }
        val old = fixturePage(context,"旧馆","")
        val today = fixturePage(context,"新馆","")
        val unknown = fixturePage(context,"旧版","")
        db.execSQL("UPDATE page SET created_at=?,updated_at=? WHERE record_key=?",arrayOf<Any>(start-1,start,old))
        db.execSQL("UPDATE page SET created_at=? WHERE record_key=?",arrayOf<Any>(midnight,today))
        db.execSQL("UPDATE page SET updated_at=? WHERE record_key=?",arrayOf<Any>(start,unknown))
        JournalStore.saveBlock(context,null,start-1,EntryDraft("旧展",pages=setOf(old)),null)
        JournalStore.saveBlock(context,null,start,EntryDraft("展馆",pages=setOf(old,today,unknown)),null)
        JournalStore.saveBlock(context,null,midnight-1,EntryDraft("闭馆",pages=setOf(unknown)),null)
        JournalStore.saveBlock(context,null,midnight,EntryDraft("次日",pages=setOf(today)),null)
        val time = com.locusable.admh.application.memory.ConversationTime(now)
        val search = com.locusable.admh.application.memory.journalSearchTools(context,time,mutableMapOf(),mutableMapOf()) {}
            .getValue("search_entities")
        val resolver = com.locusable.admh.application.memory.conversationTools(context,time,mutableMapOf()) {}
            .getValue("resolve_search_date_range")
        suspend fun yesterday(): JSONObject {
            resolver.execute(JSONObject().put("date","2026-12-09"))
            return search.execute(JSONObject().put("date_basis","created"))
        }
        val result = yesterday()
        assertEquals(1,result.getInt("total"))
        assertFalse(result.getBoolean("creation_history_complete"))
        assertEquals("青石桥",result.getJSONArray("entities").getJSONObject(0).getString("name"))
        assertEquals(time.local(start),result.getJSONArray("entities").getJSONObject(0).getString("created_at"))
        assertEquals(1,search.execute(JSONObject().put("date_basis","created").put("offset",1)).getInt("total"))
        val linked = search.execute(JSONObject())
        assertEquals("journal",linked.getString("date_basis"))
        assertEquals(3,linked.getInt("total"))
        assertFalse(linked.has("creation_history_complete"))
        val rows = linked.getJSONArray("entities")
        val byName = (0 until rows.length()).map(rows::getJSONObject).associateBy { it.getString("name") }
        assertEquals(1,byName.getValue("旧馆").getInt("entry_count"))
        assertEquals(1,byName.getValue("新馆").getInt("entry_count"))
        assertEquals(2,byName.getValue("旧版").getInt("entry_count"))
        assertTrue(byName.getValue("旧版").isNull("created_at"))
        val first = search.execute(JSONObject().put("date_basis","first_journal"))
        assertEquals(2,first.getInt("total"))
        assertEquals(0,search.execute(JSONObject().put("date_basis","first_journal").put("query","旧馆")).getInt("total"))
        assertEquals(start to midnight,time.bounds())
        resolver.execute(JSONObject().put("date","2026-12-10"))
        assertEquals(1,search.execute(JSONObject()).getInt("total"))
        assertEquals(0,search.execute(JSONObject().put("date_basis","first_journal")).getInt("total"))
        resolver.execute(JSONObject().put("all_history",true))
        assertEquals(0L,time.bounds().first)
        assertEquals(4,search.execute(JSONObject()).getInt("total"))
        JournalOrganization.renamePage(context,entity(),"石桥").apply(context)
        assertEquals("石桥",yesterday().getJSONArray("entities").getJSONObject(0).getString("name"))
        JournalOrganization.deletePage(context,entity()).apply(context)
        assertEquals(0,yesterday().getInt("total"))
        JournalHistory.undo(JournalHistory.list(db,0).first(),"撤销").apply(context)
        assertEquals(start,entity().createdAt)
        assertEquals(1,yesterday().getInt("total"))
        assertEquals(setOf(bridge.id),JournalStore.blocks(db,id=link).single().pages)
    }

    @Test fun versionTwentyOneOnlyRecoversEntityDatesProvenByCreationSnapshots() {
        val file = java.io.File(com.locusable.admh.data.AppStorage.directory(context,"memory"),"journal.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.execSQL("""CREATE TABLE page(ID INTEGER PRIMARY KEY AUTOINCREMENT,record_key TEXT UNIQUE,
                name TEXT,description TEXT,updated_at INTEGER)""")
            old.execSQL("""INSERT INTO page VALUES(7,'a','桥','',300),(8,'b','展馆','',400)""")
            old.execSQL("CREATE TABLE journal_change(ID INTEGER PRIMARY KEY,previous TEXT,applied TEXT,undone_at INTEGER)")
            old.execSQL("""INSERT INTO journal_change VALUES(1,'{"page":[]}','{"page":[["a","桥","",100]]}',NULL),
                (2,'{"page":[["b","旧馆",50]]}','{"page":[["b","展馆",400]]}',NULL)""")
            old.version = 21
        }
        val db = RecordingDatabase.get(context).readableDatabase
        assertEquals(RecordingDatabase.VERSION,db.version)
        db.rawQuery("SELECT ID,created_at,updated_at FROM page ORDER BY ID",null).use {
            assertTrue(it.moveToFirst())
            assertEquals(7,it.getInt(0))
            assertEquals(100L,it.getLong(1))
            assertEquals(300L,it.getLong(2))
            assertTrue(it.moveToNext())
            assertEquals(8,it.getInt(0))
            assertTrue(it.isNull(1))
        }
    }

    @Test fun taskSearchUsesTheSameCaseFoldingWithAndWithoutAliases() {
        val db = RecordingDatabase.get(context).writableDatabase
        val id = JournalStore.put(db,null,1000,EntryDraft("Résumé","Überblick","todo"),null)
        fun verify() {
            for (term in listOf("RÉSUMÉ","überblick")) {
                val result = JournalStore.taskPage(db,false,term,10)
                assertEquals(1,result.open)
                assertEquals(id,result.tasks.single().id)
            }
        }
        verify()
        val page = fixturePage(context,"小林","")
        db.execSQL("INSERT INTO block_page(block_id,page_id,origin) VALUES(?,?,'agent')",arrayOf(id,page))
        db.execSQL("INSERT INTO page_alias(page_id,name,created_at) VALUES(?,?,0)",arrayOf(page,"老林"))
        verify()
    }

    @Test fun taskPageUsesRootContextAndGuardsUndoAgainstLaterEdits() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val root = JournalStore.put(db, null, 100, EntryDraft("[[ADMH]] 首页评审"), null)
        val topic = JournalStore.put(db, null, 150, EntryDraft("移动端"), root)
        val task = EntryDraft("修改首页", "字号调大 10%", "todo")
        val nested = JournalStore.put(db, null, 200, task, topic)
        val other = JournalStore.put(db, null, 300, task.copy(body = "检查间距"), null)
        fun page(term: String = "", done: Boolean = false, limit: Int = 20) =
            JournalStore.taskPage(db, done, term, limit)
        assertEquals(2, JournalStore.openTaskCount(db))
        assertEquals(listOf(other, nested), page("修改首页").tasks.map { it.id })
        assertEquals(2, page(limit = 1).open)
        assertNull(page(limit = 1).tasks.single().eventTitle)
        val row = page(" admh 首页 ").tasks.single()
        assertEquals(nested, row.id)
        assertEquals("ADMH 首页评审", row.eventTitle)
        assertEquals(nested, page("%").tasks.single().id)
        assertEquals("字号调大 10%", page("%").tasks.single().matchExcerpt)
        assertEquals(0, page("_").open)
        JournalStore.toggleTask(context, row.id, row.revision, row.done)
        assertEquals(1, JournalStore.openTaskCount(db))
        assertEquals(other, page().tasks.single().id)
        assertEquals(0, page("ADMH").open)
        val finished = page("ADMH", done = true)
        assertEquals(1, finished.completed)
        assertEquals(row.copy(done = true, revision = row.revision + 1), finished.tasks.single())
        val block = JournalStore.blocks(db, id = nested).single()
        JournalStore.saveBlock(context, block, block.at, task.copy(title = "调整字号"), topic)
        val undo = runCatching { JournalStore.toggleTask(context, nested, row.revision + 1, true) }
        assertTrue(undo.exceptionOrNull() is IllegalStateException)
        assertEquals("调整字号", page(done = true).tasks.single().title)
        assertEquals(other, page().tasks.single().id)
    }

    @Test fun renamedPagesStayConsistentAcrossTasksReferencesWidgetAndSharedTranscript() = runBlocking {
        val day = com.locusable.admh.domain.memory.MemoryDay(java.time.LocalDate.now(), java.time.ZoneId.systemDefault())
        val db = RecordingDatabase.get(context).writableDatabase
        val page = fixturePage(context, "小林", "")
        val speech = MemorySegment("shared", "s", day.start, day.start + 1000, "小林发样张")
        MemoryStore.save(context, speech)
        val event = JournalStore.put(db, null, day.start, EntryDraft("小林的周会", pages = setOf(page)), null)
        val draft = EntryDraft("问小林", "确认样张", "todo", setOf(page), setOf(speech.id))
        val a = JournalStore.put(db, null, day.start + 1, draft, event, newId = "a")
        val z = JournalStore.put(db, null, day.start + 1, draft.copy(title = "第二条"), event, newId = "z")
        db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)", arrayOf(z,a))
        db.execSQL("UPDATE block_page SET origin='excluded' WHERE block_id=? AND page_id=?", arrayOf(z,page))
        JournalOrganization.renamePage(context, JournalStore.pages(db).single(), "林老师").apply(context)
        val tasks = JournalStore.taskPage(db,false,"林老师的周会",10)
        assertEquals(2,tasks.open)
        assertEquals(listOf(a,z),tasks.tasks.map { it.id })
        assertEquals(listOf(a,z),JournalStore.taskPage(db,false,"",10).tasks.map { it.id })
        assertEquals("问林老师",JournalStore.taskPage(db,false,"问林老师",1).tasks.single().title)
        assertEquals("问林老师",JournalStore.linkedEntries(db,z).single().title)
        val headings = JournalStore.dayHeadings(db,day)
        assertEquals(listOf("林老师的周会","问林老师","第二条"),headings.map { it.title })
        fun origin(block: String? = null) = JournalStore.transcriptLinks(db,listOf(speech.id),JournalStore.pages(db),block)
            .getValue(speech.id)
        assertEquals(listOf(a to "问林老师", z to "第二条"),origin(z).entries)
        fun denied(block: String? = null) = origin(block).excludedPages
        assertTrue(denied().isEmpty())
        assertTrue(denied(a).isEmpty())
        assertEquals(setOf(page),denied(z))
        db.execSQL("UPDATE block_page SET origin='excluded' WHERE block_id=?", arrayOf(a))
        assertEquals(setOf(page),denied())
        assertEquals("小林发样张",MemoryStore.read(db,speech.id)?.text)
    }

    @Test fun widgetHeadingsMatchTheFullDayEvenAcrossMidnightAndTiedTimes() {
        val day = com.locusable.admh.domain.memory.MemoryDay(
            java.time.LocalDate.of(2026, 12, 18), java.time.ZoneId.of("Asia/Shanghai"))
        val db = RecordingDatabase.get(context).writableDatabase
        fun note(at: Long, title: String, parent: String? = null) =
            JournalStore.put(db, null, at, EntryDraft(title), parent)
        val previous = note(day.start - 1, "Yesterday")
        val first = note(day.start, "Continuation", previous)
        val meeting = note(day.start + 1000, "Meeting")
        val topics = (1..30).map { note(day.start + 2000, "Topic $it", meeting) }
        val last = note(day.end - 1, "Today")
        note(day.end, "Tomorrow")

        val headings = JournalStore.dayHeadings(db, day)
        val full = JournalStore.blocks(db, day.start, day.end, ascending = true, limit = Int.MAX_VALUE)
        assertEquals(full.map { JournalHeading(it.id, it.at, it.title, it.parent) }, headings.map { it.copy(number=0) })
        assertEquals(headings.size,headings.map { it.number }.toSet().size)
        val rows = com.locusable.admh.widget.journalWidgetRows(headings, day.zone)
        assertEquals(listOf(last, meeting) + topics + first, rows.map { it.id })
        assertEquals(0, rows.last().depth)
    }

    @Test fun summaryToolBuildsMarkdownWithoutFieldLabels() = runBlocking {
        val tool = JournalAgent.summaryTool()
        val result = tool.prepare(JSONObject().put("title", "标题：日历收起来了")
            .put("abstract", "摘要：首页只留了今天的日期。").put("body", "正文：点开月历，下面的记录还在原来的位置。"))
        assertEquals("# 日历收起来了\n\n> 首页只留了今天的日期。\n\n点开月历，下面的记录还在原来的位置。", result)
        assertTrue(tool.description.isNotBlank())
    }

    @Test fun anUnfinishedSummaryRetainsItsPlace() = runBlocking {
        val now = java.time.ZonedDateTime.parse("2026-12-16T23:31:00+08:00[Asia/Shanghai]")
        val day = com.locusable.admh.domain.memory.MemoryDay(now.toLocalDate(), now.zone)
        val earlier = day.copy(date = day.date.minusDays(1))
        val invalid = earlier.copy(date = earlier.date.minusDays(1))
        JournalStore.saveBlock(context, null, invalid.start + 1000, EntryDraft("Invalid"), null)
        JournalStore.saveBlock(context, null, earlier.start + 1000, EntryDraft("Long"), null)
        JournalStore.saveBlock(context, null, day.start + 1000, EntryDraft("Today"), null)
        val seen = mutableListOf<String>()
        assertTrue(JournalAgent.finishDueDays(context,{},now) { _,rows ->
            seen.add(rows.single().title)
            throw com.locusable.admh.agent.AgentRequestLimitException(6)
        })
        assertEquals(listOf("Invalid"),seen)
        assertTrue(JournalAgent.finishDueDays(context,{},now) { _,_ -> error("Still cooling down") })
        RecordingDatabase.get(context).writableDatabase.execSQL("UPDATE journal_backoff SET retry_at=0")
        seen.clear()
        assertTrue(JournalAgent.finishDueDays(context,{},now) { _,rows -> rows.single().title.also { seen.add(it) } })
        assertEquals(listOf("Invalid","Long","Today"),seen)
        assertTrue(JournalAgent.finishDay(context, {}, now) { _, _ -> error("Duplicate summary") })
    }

    @Test fun dailySummaryUpgradeAndLateRecords() = runBlocking {
        val due = java.time.ZonedDateTime.parse("2026-12-16T23:30:00+08:00[Asia/Shanghai]")
        val day = com.locusable.admh.domain.memory.MemoryDay(due.toLocalDate(),due.zone)
        val file = java.io.File(com.locusable.admh.data.AppStorage.directory(context,"memory"),"journal.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.createMemoryTables()
            old.createJournalBeforeCategories()
            old.execSQL("INSERT INTO block(id,occurred_at,kind,title,body) VALUES('before',?,'todo','Before','')",
                arrayOf(day.start+5000))
            old.execSQL("DELETE FROM journal_dirty")
            old.execSQL("INSERT INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(day.start,day.end,"Early"))
            old.execSQL("INSERT INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(day.start-86400000L,day.start,"Previous"))
            old.version = 1
        }
        val upgraded = RecordingDatabase.get(context).writableDatabase
        val rows = JournalStore.blocks(upgraded)
        assertEquals(rows.map { it.id },BlockLinks.next(upgraded)!!.pending)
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
        assertFalse(JournalStore.pages(db).any { it.id == lin })
        assertTrue(JournalStore.pages(db, includeUnlinked = true).any { it.id == lin })
        assertEquals(id,JournalStore.blocks(db,query="admh").single().id)
        assertTrue(runCatching { JournalStore.saveBlock(context,original,1000,EntryDraft("stale"),null) }.isFailure)
        assertTrue(JournalStore.blocks(db,start=1001).isEmpty())
    }

    @Test fun pagesHideAfterLastLinkAndReappearWithSameIdentity() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val page = fixturePage(context, "书房", "收纳")
        val draft = EntryDraft("放好护照", pages = setOf(page))
        val first = JournalStore.saveBlock(context, null, 1000, draft, null)
        val second = JournalStore.saveBlock(context, null, 2000, draft, null)
        assertEquals(2, JournalStore.pages(db).single().count)
        db.execSQL("UPDATE block_page SET origin='excluded' WHERE block_id=?", arrayOf(first))
        assertEquals(1, JournalStore.pages(db).single().count)
        assertEquals(1,db.delete("block", "record_key=?", arrayOf(second)))
        assertTrue(JournalStore.pages(db).isEmpty())
        val source = MemorySegment("new-source", "s", 3000, 3010, "钥匙放在书房")
        MemoryStore.save(context, source)
        JournalStore.commit(context, listOf(source), listOf(EntryDraft("收好钥匙",
            sources = setOf(source.id), newPages = setOf("书房"))))
        val restored = JournalStore.pages(db).single()
        assertEquals(page, restored.id)
        assertEquals("收纳", restored.description)
        assertEquals(1, restored.count)
    }

    @Test fun entityAliasKeepsOriginalTextAndResolvesExistingAndNewMentions() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val id = fixturePage(context,"星河项目","项目原始描述")
        val first = MemorySegment("first","session",5000,5100,"星河项目确认了时间")
        MemoryStore.save(context,first)
        JournalStore.commit(context,listOf(first),listOf(
            EntryDraft("星河项目","星河项目的结论",pages=setOf(id),sources=setOf(first.id))))
        val day = com.locusable.admh.domain.memory.MemoryDay(java.time.LocalDate.ofEpochDay(0),java.time.ZoneOffset.UTC)
        assertTrue(JournalStore.summary(context,day,JournalStore.blocks(db),"星河项目摘要"))
        val page = JournalStore.pages(db).single()
        val plan = JournalOrganization.alias(context,page,"银河计划",remove=false)
        assertTrue(JournalStore.pages(db).single().aliases.isEmpty())
        plan.apply(context)
        assertEquals("星河项目摘要",db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString())
        JournalStore.message(context,true,"银河计划的进展？")
        val later = MemorySegment("later","session",5200,5300,"银河计划继续推进")
        MemoryStore.save(context,later)
        JournalStore.commit(context,listOf(later),listOf(
            EntryDraft("继续讨论","银河计划继续推进",newPages=setOf("银河计划"),sources=setOf(later.id))))
        val current = JournalStore.pages(db).single()
        assertEquals(page.copy(count=2,aliases=listOf("银河计划")),current)
        assertEquals("银河计划的进展？",JournalStore.messages(db).single().text)
        assertEquals(first.text,MemoryStore.read(db,first.id)?.text)
        assertEquals(later.text,MemoryStore.read(db,later.id)?.text)
        assertEquals(0L,db.compileStatement("SELECT count(*) FROM journal_summary").simpleQueryForLong())
        for (query in listOf(page.name,"银河计划")) {
            assertEquals(2,JournalStore.blocks(db,query=query).size)
            assertEquals(listOf(later.id,first.id),MemoryStore.search(db,query,0,6000,0,10).map { it.id })
            assertEquals(listOf(later.id,first.id),MemoryStore.searchTranscripts(db,query,10).map { it.id })
        }
        val note = JournalStore.saveBlock(context,null,5400,EntryDraft("继续讨论[[银河计划]]"),null)
        assertEquals(setOf(id),JournalStore.blocks(db,id=note).single().pages)
        assertEquals(1,JournalStore.pages(db,true).size)
    }

    @Test fun aliasConflictsNeverMergeEntitiesOrStealOtherAliases() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val first = fixturePage(context,"星河项目","")
        val second = fixturePage(context,"晨星项目","")
        fun page(id: String) = JournalStore.pages(db,true).single { it.id==id }
        val stale = JournalOrganization.alias(context,page(second),"Atlas",false)
        JournalOrganization.alias(context,page(first),"Atlas",false).apply(context)
        assertTrue(runCatching { stale.apply(context) }.isFailure)
        for (name in listOf("星河项目","ATLAS","晨星项目")) {
            assertTrue(runCatching { JournalOrganization.alias(context,page(second),name,false) }.isFailure)
        }
        assertEquals(listOf("Atlas"),page(first).aliases)
        assertTrue(page(second).aliases.isEmpty())
        assertEquals(2,JournalStore.pages(db,true).size)
        val other = JournalStore.saveBlock(context,null,5000,EntryDraft("AtlasPro 完成了"),null)
        val exact = JournalStore.saveBlock(context,null,5100,EntryDraft("跟进 ATLAS 的进展"),null)
        assertTrue(JournalStore.blocks(db,id=other).single().pages.isEmpty())
        assertEquals(setOf(first),JournalStore.blocks(db,id=exact).single().pages)
    }

    @Test fun lowInformationTranscriptsStayInRawButLeavePendingAndSearch() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        for ((index, text) in listOf("Yeah.", "嗯。", "あ。").withIndex()) {
            MemoryStore.save(context, MemorySegment("noise-$index", "s", 1000L + index, 1100L + index, text))
        }
        val useful = MemorySegment("useful-fragment", "s", 2000, 2100, "就20分")
        MemoryStore.save(context, useful)
        assertEquals(setOf(useful.id), JournalStore.pending(db, 3000, 10).map { it.id }.toSet())
        assertEquals("Yeah.", MemoryStore.read(db, "noise-0")?.text)
        assertTrue(MemoryStore.search(db, "Yeah", 0, 3000, 0, 10).isEmpty())
        assertEquals(listOf(useful.id), MemoryStore.search(db, "就20分", 0, 3000, 0, 10).map { it.id })
    }

    @Test fun categoriesAndReferencesPersist() = runBlocking {
        val db = RecordingDatabase.get(context).readableDatabase
        val first = JournalStore.saveBlock(context,null,1000,EntryDraft("Lunch","19.50 CNY"),null)
        val item = EntryDraft("Keys","Drawer",categories=setOf("items"))
        val second = JournalStore.saveBlock(context,null,2000,item,null)
        assertEquals(second,JournalStore.blocks(db,query="Drawer").single().id)
        assertEquals(second,JournalStore.blocks(db,category="items").single().id)
        assertEquals("note",JournalStore.blocks(db,category="items").single().kind)
        assertTrue(runCatching { JournalStore.put(db,null,3000,item.copy(kind="item"),null) }.isFailure)
        db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)",arrayOf(first,second))
        assertEquals("Keys",JournalStore.related(db,first,false)[second])
        assertEquals("Lunch",JournalStore.related(db,second,true)[first])
        db.execSQL("DELETE FROM block_reference WHERE source=? AND target=?",arrayOf(first,second))
        assertTrue(JournalStore.related(db,second,true).isEmpty())
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun newChatNotesSaveImmediatelyAndSingleTitleEditsWait() = runBlocking {
        val model = JournalChatModel()
        val db = RecordingDatabase.get(context).readableDatabase
        val answer = JournalAgent.Answer("答复", emptyList())
        model.handleAnswer(context, answer)
        assertTrue(JournalStore.blocks(db).isEmpty())
        val tools = JournalChangeTools(context,"记下护照的位置",emptyMap(),emptyMap()) {}
        val action = tools.tools(ConversationTime(java.time.ZonedDateTime.now())).getValue("create_journal")
            .execute(JSONObject().put("title","护照放在书房"))
        model.handleAnswer(context, answer.copy(confirmation = tools.select(action.getString("action_id")), autoApplyAllowed = true, appliedText = "记下了，护照在书房。"))
        assertEquals("记下了，护照在书房。", JournalStore.messages(db).first().text)
        val saved = JournalStore.blocks(db).single()
        assertEquals("护照放在书房", saved.title)
        assertNull(model.confirmation)
        model.handleAnswer(context, answer.copy(confirmation = JournalChange(saved,"护照放在抽屉").proposal(), appliedText = "护照的位置改成了抽屉。"))
        assertEquals(answer.text, JournalStore.messages(db).first().text)
        assertEquals(saved, JournalStore.blocks(db).single())
        assertEquals("护照放在抽屉", model.confirmation?.change?.newTitle)
    }

    @Test fun legacyPermissionStillRequiresConfirmationAndAutoApplyChecksRevisions() = runBlocking {
        val isolated=object:ContextWrapper(context) {
            override fun getSharedPreferences(name:String,mode:Int)=super.getSharedPreferences("test-"+root.name,mode)
        }
        val permissions=com.locusable.admh.data.settings.JournalPermissions
        val db=RecordingDatabase.get(context).writableDatabase
        val id=JournalStore.saveBlock(context,null,1000,EntryDraft("Before"),null)
        val old=JournalStore.blocks(db,id=id).single()
        val delete=JournalChange(old,null).proposal()
        try {
            val model = JournalChatModel()
            val answer = JournalAgent.Answer("删除日记",emptyList(),confirmation=delete,autoApplyAllowed=true,
                appliedText="这篇日记已删除。")
            assertFalse(permissions.autoApplyDangerous(isolated))
            isolated.getSharedPreferences("journal-actions",Context.MODE_PRIVATE).edit().putBoolean("destructive",true).apply()
            assertFalse(permissions.autoApplyDangerous(isolated))
            model.handleAnswer(isolated,answer)
            assertEquals(delete,model.confirmation)
            assertEquals(old,JournalStore.blocks(db,id=id).single())
            permissions.setAutoApplyDangerous(isolated,true)
            model.onAutomationEnabled(isolated)
            assertNull(model.confirmation)
            model.handleAnswer(isolated,answer,autoApplyAtSend=false)
            assertEquals(R.string.j_auto_apply_changed, model.error)
            assertNull(model.confirmation)
            assertEquals(old,JournalStore.blocks(db,id=id).single())
            JournalStore.applyChange(isolated,JournalChange(old,"After"))
            model.handleAnswer(isolated,answer)
            assertEquals(R.string.j_conflict,model.error)
            val current=JournalStore.blocks(db,id=id).single()
            assertEquals("After",current.title)
            val retry = JournalChatModel()
            retry.handleAnswer(isolated,answer.copy(confirmation=JournalChange(current,null).proposal()))
            assertNull(retry.confirmation)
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
        db.execSQL("INSERT INTO speaker_profile(record_key,name,embedding,model_version,is_self,created_at) VALUES('someone','Other','',?,0,0)",arrayOf(version))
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
        db.execSQL("INSERT INTO speaker_profile(record_key,name,embedding,model_version,is_self,created_at) VALUES(?, '我', '', ?, 1, 0)",
            arrayOf(self,com.locusable.admh.speaker.SpeakerModelStore.VERSION))
        val row = MemorySegment("source","session",1000,2000,"I will share the prototype",
            com.locusable.admh.speaker.SpeakerMatch(self,"matched",1f))
        MemoryStore.save(context,row)
        val rows = JournalStore.pending(db,3000,10)
        assertEquals(1,rows.size)
        fun draft() = JSONObject().put("title","Prototype").put("body","Share it")
            .put("category_ids",JSONArray()).put("kind","todo")
            .put("sources",JSONArray().put(row.id)).put("pages",JSONArray().put(page))
        fun parse(second: JSONObject): List<EntryDraft> {
            val output = blockOutput(draft().put("kind","note").put("title","Design"),second,title="Meeting",
                overview="Share the design prototype.")
            val parsed = JournalAgent.parse(output,rows,JournalStore.pages(db,includeUnlinked=true))
            return EventPlanner.plan(parsed,rows,emptyMap())
        }
        assertTrue(runCatching { parse(draft().put("sources",JSONArray().put("unknown"))) }.isFailure)
        assertEquals("note",parse(draft()).last().kind)
        assertEquals("note",parse(draft().put("commitment_sources",JSONArray().put("outside"))).last().kind)
        val drafts = parse(draft().put("commitment_sources",JSONArray().put(row.id)))
        JournalStore.commit(context,rows,drafts)
        assertTrue(runCatching { JournalStore.commit(context,rows,drafts) }.isFailure)
        assertEquals(3,JournalStore.blocks(db,page=page).size)
        val parent = JournalStore.blocks(db).single { it.parent == null }
        val child = JournalStore.blocks(db,parent=parent.id).single { it.kind == "todo" }
        assertEquals(row.id,JournalStore.sources(db,child.id).single().id)
        JournalStore.complete(context,child)
        assertTrue(JournalStore.blocks(db).single { it.kind == "todo" }.done)
        assertTrue(JournalStore.pending(db,3000,10).isEmpty())
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun messageStepsAndDeepNestingSurviveReload() = runBlocking {
        val row=MemorySegment("one","a",1000,1200,"Project review")
        MemoryStore.save(context,row)
        val drafts = (0..2).map { i -> EntryDraft("Level $i",parentIndex=i-1,sources=setOf(row.id)) }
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

    @Test fun streamingRoutesOnlyAnswerArgumentsToPreview() {
        val updates = mutableListOf<String>()
        val decoder = com.locusable.admh.application.memory.JournalAnswerStream { updates.add(it) }
        val events = listOf(
            """{"type":"response.output_item.added","output_index":1,"item":{"type":"function_call","name":"search_entities"}}""",
            """{"type":"response.output_item.added","output_index":2,"item":{"type":"function_call","name":"answer_journal"}}""",
            """{"type":"response.function_call_arguments.delta","output_index":1,"delta":"{\"answer\":\"隐藏\"}"}""",
            """{"type":"response.function_call_arguments.delta","output_index":2,"delta":"{\"answer\":\"周"}""",
            """{"type":"response.function_call_arguments.delta","output_index":2,"delta":"五\"}"}""",
            """{"type":"response.completed","response":{"status":"completed"}}"""
        ).joinToString("") { "data: $it\n\n" }
        val result = com.locusable.admh.ai.ResponsesStream.read(events.byteInputStream(), {}, {},
            onToolDelta = { name, delta -> if (name == "answer_journal") decoder.append(delta) })
        assertEquals(listOf("周", "周五"), updates)
        assertEquals("completed", JSONObject(result).getString("status"))
    }

    @Test fun extractionKeepsLowInformationRepliesOnDevice() = runBlocking {
        val rows = listOf(MemorySegment("plan","s",1000,1500,"明天下午三点发布可以吗"),
            MemorySegment("response","s",2000,2200,"可以"), MemorySegment("other","t",2100,2300,"好"))
        MemoryStore.saveSegments(context, rows)
        JournalAgent.organize(context,3000,com.locusable.admh.ai.AiConfig(model="test"),{}) { _,_,request ->
            val batch = request.payload("segments")
            val parts = batch.getJSONArray("segments")
            assertEquals(1,parts.length())
            assertFalse(batch.has("context_replies"))
            assertFalse(batch.toString().contains("\"可以\""))
            assertFalse(batch.toString().contains("\"好\""))
            resultResponse("organize_journal",JSONObject("""{"events":[],"page_descriptions":[]}"""))
        }
        Unit
    }

    @Test fun firstPassLinksRetrievedHistoryAndLocalTopicsWithoutReview() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val config = com.locusable.admh.ai.AiConfig(model="replay-only")
        val at = java.time.ZonedDateTime.parse("2026-12-10T10:00+08:00").toInstant().toEpochMilli()
        val vector = FloatArray(384).apply { this[3] = 1f }
        val old = MemorySegment("old","old",at-172800000,at-172799900,"委员会批准采购一批展柜")
        MemoryStore.save(context,old)
        JournalStore.commit(context,listOf(old),listOf(EntryDraft("采购获批",sources=setOf(old.id))),batch=EventBatch())
        val approval = JournalStore.blocks(db).single()
        JournalVectors.save(context,JournalVectors.pending(context).single { it.id == approval.id },vector)
        repeat(4) { i ->
            val passage = MemorySegment("old$i","other",at-86400000+i,at-86399900+i,"另约周末徒步时间")
            MemoryStore.save(context,passage)
            JournalStore.commit(context,listOf(passage),listOf(EntryDraft("徒步$i",sources=setOf(passage.id))),batch=EventBatch())
        }
        val texts = listOf("送到的玻璃柜今天开始验收","两扇门的锁芯坏了","因为锁芯损坏已经联系厂家要求退款")
        val rows = texts.mapIndexed { i,text -> MemorySegment("new$i","new",at+i*1000,at+i*1000+100,text) }
        MemoryStore.saveSegments(context,rows)
        rows.forEach { MemoryVectors.save(context,it,vector) }
        assertFalse(approval.id in JournalRecall.candidates(db,at-3600000,at,emptyList()))
        var calls = 0
        JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,request ->
            calls++
            val input = request.payload("segments")
            val history = input.getJSONArray("existing_blocks")
            val prior = (0 until history.length()).map(history::getJSONObject).single { it.getString("title") == approval.title }
            assertTrue(prior.getBoolean("read_only"))
            fun topic(i: Int, title: String, vararg related: String) = JSONObject()
                .put("title",title).put("body",texts[i]).put("kind","note").put("merge_into","")
                .put("pages",JSONArray()).put("people",JSONArray()).put("related",JSONArray(related.toList()))
                .put("sources",JSONArray().put(input.getJSONArray("segments").getJSONObject(i).getString("id")))
            val submission = blockOutput(topic(0,"到货",prior.getString("id")),topic(1,"质量"),title="验收",
                overview="玻璃柜到货验收，两扇门的锁芯损坏。")
            submission.getJSONArray("events").put(JSONObject().put("topics",JSONArray().put(topic(2,"退款","T2"))))
            resultResponse("organize_journal",submission)
        }
        val current = JournalStore.blocks(db,start=at).associateBy { it.title }
        assertEquals(4,current.size)
        assertEquals(current.getValue("验收").id,current.getValue("质量").parent)
        assertEquals(setOf(approval.id),JournalStore.related(db,current.getValue("到货").id,false).keys)
        assertEquals(setOf(current.getValue("质量").id),JournalStore.related(db,current.getValue("退款").id,false).keys)
        assertEquals(setOf(current.getValue("退款").id),JournalStore.related(db,current.getValue("质量").id,true).keys)
        assertEquals(approval,JournalStore.blocks(db,id=approval.id).single())
        assertNull(BlockLinks.next(db))
        assertEquals(1,calls)
    }

    @Test fun newAspectContinuesTheOriginalNoteWithoutDuplicatingIt() = runBlocking {
        val config = com.locusable.admh.ai.AiConfig(model = "replay-only")
        val db = RecordingDatabase.get(context).readableDatabase
        val first = MemorySegment("meeting-start","session",1000,1100,"新版发布先给内部账号开放")
        MemoryStore.save(context,first)
        JournalStore.commit(context,listOf(first),listOf(EntryDraft("灰度范围","先给内部账号开放",sources=setOf(first.id))))
        val root = JournalStore.blocks(db).single()
        JournalStore.saveBlock(context,null,1200,EntryDraft("私人笔记"),null)
        val next = MemorySegment("meeting-next","session",2000,2100,"周五扩大到一成用户。新版崩溃率超过百分之一就回滚")
        MemoryStore.save(context,next)
        fun entry(title: String, body: String) = JSONObject().put("title",title).put("body",body)
            .put("category_ids",JSONArray()).put("kind","note").put("pages",JSONArray()).put("people",JSONArray()).put("sources",JSONArray().put(next.id))
        JournalAgent.organize(context,3000,config,{}) { _,_,request ->
            val existing = request.payload("existing_blocks").getJSONArray("existing_blocks")
            assertEquals(1,existing.length())
            val code = existing.getJSONObject(0).getString("id")
            val source = request.payload("segments").getJSONArray("segments").getJSONObject(0).getString("id")
            val update = entry(root.title,"周五扩大到一成用户").put("merge_into",code)
            val topic = entry("回滚条件","崩溃率超过百分之一")
            for (item in listOf(update,topic)) item.put("sources",JSONArray().put(source))
            resultResponse("organize_journal",blockOutput(update,topic,root=code,
                overview="新版先给内部账号开放，周五扩大到一成用户，崩溃率超过百分之一就回滚。"))
        }
        val blocks = JournalStore.blocks(db,recordedOnly=true)
        assertEquals(3,blocks.size)
        val parent = blocks.single { it.parent == null }
        assertEquals(root.id,parent.id)
        assertEquals(first.startedAt,parent.at)
        val aspects = blocks.filter { it.parent == parent.id }
        assertEquals(setOf("灰度范围","回滚条件"),aspects.map { it.title }.toSet())
        val rollout = aspects.single { it.title == "灰度范围" }
        val rollback = aspects.single { it.title == "回滚条件" }
        assertEquals("先给内部账号开放\n周五扩大到一成用户",rollout.body)
        assertTrue(parent.body.contains("周五扩大到一成用户"))
        assertTrue(parent.body.contains(rollback.body))
        assertEquals(listOf(first.id,next.id),JournalStore.sourceIds(db,parent.id))
        assertEquals(listOf(first.id,next.id),JournalStore.sourceIds(db,rollout.id))
        assertEquals(listOf(next.id),JournalStore.sourceIds(db,rollback.id))
        assertTrue(JournalStore.pending(db,3000,10).isEmpty())
        fun invalid(item: JSONObject) = runCatching {
            JournalAgent.parse(blockOutput(item),listOf(next),emptyList(),mapOf(root.id to root))
        }.isFailure
        assertTrue(invalid(entry("补充","内容").put("merge_into","unknown")))
        assertTrue(invalid(entry("问卷","内容").put("kind","todo").put("merge_into",root.id)))
    }

    @Test fun lateSpeakerResultLeavesTranscriptPendingForAnotherPass() = runBlocking {
        val db = RecordingDatabase.get(context).writableDatabase
        val row = MemorySegment("late-match","session",1000,1100,"我会处理")
        MemoryStore.save(context,row)
        db.execSQL("UPDATE ambient_memory SET speaker_status='other' WHERE record_key=?",arrayOf(row.id))
        assertTrue(runCatching { JournalStore.commit(context,listOf(row),emptyList()) }.isFailure)
        assertEquals("other",JournalStore.pending(db,2000,10).single().speaker.status)
    }

    @Test fun skippedConversationKeepsTranscriptWithoutRetryOrJournalEntries() = runBlocking {
        val config = com.locusable.admh.ai.AiConfig(model = "replay-only")
        val db = RecordingDatabase.get(context).readableDatabase
        val row = MemorySegment("small-talk", "session", 1000L, 1100L, "嗯，好的")
        MemoryStore.save(context, row)
        JournalAgent.organize(context, 2000, config, {}) { _, _, _ ->
            resultResponse("organize_journal", JSONObject().put("events", JSONArray())
                .put("page_descriptions", JSONArray()))
        }
        assertEquals(row.text, MemoryStore.read(db, row.id)?.text)
        assertTrue(JournalStore.blocks(db, 0L, 2000L).isEmpty())
        assertTrue(JournalStore.pages(db).isEmpty())
        assertTrue(JournalAgent.organize(context, 2000, config, {}) { _, _, _ ->
            error("Skipped segments must not be processed again")
        })
    }

    @Test fun organizationBuildsAndReusesOnlyGroundedPages() = runBlocking {
        val config = com.locusable.admh.ai.AiConfig(model="replay-only")
        val requests = mutableListOf<JSONObject>()
        val db = RecordingDatabase.get(context).readableDatabase
        for ((index, text) in listOf("林澈讨论 ADMH", "ADMH 更新了", "再联系林澈").withIndex()) {
            val id = "segment-$index"
            MemoryStore.save(context, MemorySegment(id, "session", 1000L+index, 1100L+index, text))
            JournalAgent.organize(context, 2000, config, {}) { _,_,request ->
                requests.add(request)
                val entry = JSONObject().put("title", text).put("category_ids",JSONArray()).put("kind", "note").put("body", "")
                    .put("sources", JSONArray().put(fixtureCode(context,JournalId.SOURCE,id))).put("pages", JSONArray()).put("people", JSONArray())
                    .put("new_pages", JSONArray(listOf("ADMH", "admh", "林澈", "无来源", " ")))
                val descriptions = JSONArray()
                    .put(JSONObject().put("id", "").put("name", "ADMH").put("description", "ADMH 项目"))
                    .put(JSONObject().put("id", "").put("name", "林澈").put("description", "共同讨论项目的伙伴"))
                resultResponse("organize_journal", blockOutput(entry)
                    .put("page_descriptions", descriptions))
            }
        }
        val pages = JournalStore.pages(db)
        assertEquals(mapOf("ADMH" to 2, "林澈" to 2), pages.associate { it.name to it.count })
        assertEquals(mapOf("ADMH" to "ADMH 项目", "林澈" to "共同讨论项目的伙伴"),
            pages.associate { it.name to it.description })
        assertTrue(JournalStore.pending(db, 2000, 10).isEmpty())
        val before = requests[1]
        val after = requests[2]
        assertEquals(before.getString("instructions"), after.getString("instructions"))
        assertEquals(before.getJSONArray("tools").toString(), after.getJSONArray("tools").toString())
        assertEquals(before.getJSONArray("input").get(0).toString(), after.getJSONArray("input").get(0).toString())
        assertNotEquals(before.payload("segments").toString(), after.payload("segments").toString())
        assertTrue(before.payload("pages").toString().contains("ADMH"))
        assertTrue(after.payload("pages").toString().contains("林澈"))
        assertFalse(before.getJSONArray("input").getJSONObject(0).getString("content").contains("segment-"))
    }

    @Test fun pageDescriptionsCanOmitUnchangedPagesButCannotEditUnrelatedOnes() {
        val row = MemorySegment("pd-source", "session", 1, 2, "ADMH 有新进展，新页面也提到")
        val page = JournalPage("existing", "ADMH", "旧描述")
        val drafts = listOf(
            EntryDraft("更新", pages = setOf("existing"), sources = setOf(row.id)),
            EntryDraft("新建", newPages = setOf("新页面"), sources = setOf(row.id)),
        )
        fun descriptions(vararg entries: JSONObject) = JSONObject().put("page_descriptions",
            JSONArray().apply { entries.forEach { put(it) } })
        val existing = JSONObject().put("id", "existing").put("name", "ADMH").put("description", "ADMH 项目进展")
        val fresh = JSONObject().put("id", "").put("name", "新页面").put("description", "新页面当前进展")
        assertEquals(mapOf("ADMH" to "ADMH 项目进展", "新页面" to "新页面当前进展"),
            JournalAgent.parsePageDescriptions(descriptions(existing, fresh), listOf(row), drafts, listOf(page)))
        assertEquals(mapOf("新页面" to "新页面当前进展"),
            JournalAgent.parsePageDescriptions(descriptions(fresh), listOf(row), drafts, listOf(page)))
        assertTrue(JournalAgent.parsePageDescriptions(descriptions(), listOf(row), drafts, listOf(page)).isEmpty())
        assertTrue(runCatching {
            JournalAgent.parsePageDescriptions(descriptions(existing, fresh,
                JSONObject().put("id", "other").put("name", "无关").put("description", "不应更新")),
                listOf(row), drafts, listOf(page))
        }.isFailure)
        assertTrue(runCatching {
            JournalAgent.parsePageDescriptions(descriptions(existing,
                fresh.put("description", "")), listOf(row), drafts, listOf(page))
        }.isFailure)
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
                    resultResponse("answer_journal", JSONObject().put("answer", "答复 $i").put("links", JSONArray()))
                }, progress={})
            JournalStore.message(context,false,reply.text)
        }
        assertEquals("admh-answer_journal", requests.first().getString("prompt_cache_key"))
        assertEquals(requests.first().getString("prompt_cache_key"), requests[1].getString("prompt_cache_key"))
        for (request in requests.drop(2)) assertFalse(request.has("prompt_cache_key"))
        for ((i, request) in requests.withIndex()) {
            val input = request.getJSONArray("input")
            assertEquals(2*i+1, input.length())
            for (j in 0 until 2*i) {
                val old = input.getJSONObject(j)
                assertEquals(if (j%2 == 0) "user" else "assistant", old.getString("role"))
                assertFalse(JSONObject(old.getString("content")).has("now"))
                assertEquals(requests[j/2+1].getJSONArray("input").get(j).toString(), old.toString())
            }
            val current = JSONObject(input.getJSONObject(2*i).getString("content"))
            assertTrue(current.has("now"))
            assertEquals("第 ${i+1} 次提问", current.getString("question"))
        }
    }

    @Test fun agentOrganizesNewTranscriptsIntoExistingPages() = runBlocking {
        val p = fixturePage(context,"Work","Design and prototype")
        repeat(60) { fixturePage(context,"Other $it","") }
        val row = MemorySegment("m1","meeting",100000,101000,"Send the prototype")
        MemoryStore.save(context,row)
        val code = fixtureCode(context,JournalId.PAGE,p)
        val payload = blockOutput(JSONObject().put("title","Prototype")
            .put("category_ids",JSONArray()).put("kind","todo").put("commitment_sources",JSONArray().put(fixtureCode(context,JournalId.SOURCE,"m1"))).put("body","Send the prototype")
            .put("sources",JSONArray().put(fixtureCode(context,JournalId.SOURCE,"m1"))).put("people",JSONArray()).put("pages",JSONArray().put(code)))
            .put("page_descriptions",JSONArray().put(JSONObject().put("id",code).put("name","Work")
                .put("description","原型设计与交付进度")))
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
        assertEquals("原型设计与交付进度", JournalStore.pages(db).single { it.id == p }.description)
        val day = com.locusable.admh.domain.memory.MemoryDay(java.time.LocalDate.ofEpochDay(0),java.time.ZoneOffset.UTC)
        assertTrue(JournalStore.summary(context,day,listOf(linked),"Summary"))
        JournalStore.saveBlock(context,linked,linked.at,EntryDraft("Updated prototype"),null)
        assertFalse(JournalStore.summary(context,day,listOf(linked),"Stale"))
        assertEquals(0,db.rawQuery("SELECT * FROM journal_summary",null).use { it.count })
    }

    @Test fun skillsAndSourceQueriesRespectScopeAndSession() = runBlocking {
        val now = java.time.ZonedDateTime.parse("2026-12-16T12:00:00+08:00[Asia/Shanghai]")
        val time = com.locusable.admh.application.memory.ConversationTime(now)
        val tools = com.locusable.admh.application.memory.conversationTools(context, time, mutableMapOf()) {} +
            com.locusable.admh.application.memory.processingTools(context, time) {}
        suspend fun call(name: String, args: JSONObject = JSONObject()) = tools.getValue(name).execute(args)
        for (skill in listOf("timeline", "evidence", "review")) {
            val loader = com.locusable.admh.application.memory.JournalSkills.tool({ it }) {}
            assertTrue(loader.execute(JSONObject().put("name", skill)).getString("content").isNotBlank())
        }
        val at = now.minusDays(1).toInstant().toEpochMilli()
        fun segment(id: String, offset: Long, session: String = "s") =
            MemorySegment(id, session, at + offset, at + offset + 10, "测试片段")
        MemoryStore.saveSegments(context, listOf(segment("earlier", -200000), segment("before", -1000),
            segment("anchor", 0), segment("other", 100, "another"), segment("after", 1000)))
        call("resolve_search_date_range", JSONObject().put("date",now.toLocalDate().toString()))
        assertEquals(0, call("search_sources").getJSONArray("sources").length())
        val sources = call("read_source_context", JSONObject().put("id", "anchor")).getJSONArray("sources")
        assertEquals(listOf("before", "anchor", "after"), (0 until sources.length()).map { sources.getJSONObject(it).getString("id") })
        assertTrue(sources.getJSONObject(0).getBoolean("outside_query_range"))
        call("resolve_search_date_range",JSONObject().put("all_history",true))
        assertEquals(5, call("search_sources").getJSONArray("sources").length())
        assertEquals(0, call("search_sources", JSONObject().put("self_only", true)).getJSONArray("sources").length())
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
        time.selectRange(JSONObject().put("date","2026-12-16"))
        assertEquals(0,overview.execute(JSONObject()).getJSONObject("sources").getInt("count"))
        time.selectRange(JSONObject().put("date","2026-12-14").put("end_date","2026-12-16"))
        assertEquals(1,overview.execute(JSONObject()).getJSONObject("sources").getInt("count"))
    }

    @Test fun chatListsPagesAndFindsEntriesByLocalDateAndPage() = runBlocking {
        val project = fixturePage(context, "ADMH", "随身记录")
        fixturePage(context, "书房", "没有关联记录")
        val day = java.time.LocalDate.of(2026, 12, 16)
        val midnight = day.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val id = JournalStore.saveBlock(context, null, midnight, EntryDraft("确定布局", pages = setOf(project)), null)
        JournalStore.saveBlock(context, null, midnight - 1, EntryDraft("旧记录", pages = setOf(project)), null)
        JournalStore.saveBlock(context, null, midnight + 1, EntryDraft("其他项目"), null)
        val question = "查实体和当天日记"
        JournalStore.message(context, true, question)
        var turn = 0
        val answer = JournalAgent.ask(context, question, com.locusable.admh.ai.AiConfig(model="replay-only"),
            request = { _, _, request ->
                val input = request.getJSONArray("input")
                fun output() = JSONObject(input.getJSONObject(input.length() - 1).getString("output"))
                val (tool, args) = when (turn++) {
                    0 -> "search_entities" to JSONObject()
                    1 -> {
                        assertEquals(2, output().getInt("total"))
                        assertTrue(output().getJSONArray("entities").toString().contains("书房"))
                        "search_entities" to JSONObject().put("query", "随身")
                    }
                    2 -> {
                        val page = output().getJSONArray("entities").getJSONObject(0)
                        assertEquals(fixtureCode(context,JournalId.PAGE,project), page.getString("entity_id"))
                        assertEquals(2, page.getInt("entry_count"))
                        "search_journal" to JSONObject()
                    }
                    3 -> {
                        assertEquals(3, output().getJSONArray("blocks").length())
                        "resolve_search_date_range" to JSONObject().put("date",day.toString())
                    }
                    4 -> "search_journal" to JSONObject().put("entity_id",fixtureCode(context,JournalId.PAGE,project))
                    else -> {
                        val blocks = output().getJSONArray("blocks")
                        assertEquals(1, blocks.length())
                        assertEquals(fixtureCode(context,JournalId.BLOCK,id), blocks.getJSONObject(0).getString("id"))
                        "answer_journal" to JSONObject().put("answer", "确定布局").put("links", JSONArray().put(blocks.getJSONObject(0).getString("id")))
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
        val question="Rename the entry linked to Design to Draft."
        JournalStore.message(context,true,question)
        var calls=0
        val result=JournalAgent.ask(context,question,com.locusable.admh.ai.AiConfig(model="replay-only"),
            request={ _,_,request ->
                assertTrue(request.getString("instructions").contains("区分发言者"))
                val tools = request.getJSONArray("tools")
                val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
                assertEquals(names.size, names.distinct().size)
                assertTrue(names.containsAll(listOf("skill", "resolve_datetime", "load_tools", "resolve_search_date_range",
                    "search_journal", "search_entities", "search_sources", "answer_journal")))
                for (i in 0 until tools.length()) assertTrue(tools.getJSONObject(i).getString("description").isNotBlank())
                val first = calls++==0
                if (!first) {
                    assertTrue(request.toString().contains("Share the prototype"))
                    assertFalse(request.toString().contains(segment.id))
                    assertTrue(request.toString().contains(fixtureCode(context,JournalId.SOURCE,segment.id)))
                }
                val code = fixtureCode(context,JournalId.BLOCK,id)
                val (name,args) = when (calls) {
                    1 -> "search_journal" to JSONObject().put("query","Design")
                    2 -> "skill" to JSONObject().put("name","journal")
                    3 -> "read_journal" to JSONObject().put("id",code)
                    4 -> "update_journal" to JSONObject().put("block_id",code).put("title","Draft")
                    else -> {
                        val input = request.getJSONArray("input")
                        val action = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                        "answer_journal" to JSONObject().put("answer","Share the prototype").put("links",JSONArray().put(code))
                            .put("applied_answer","The entry is now titled Draft.").put("action_id",action.getString("action_id"))
                    }
                }
                JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                    .put("type","function_call").put("name",name)
                    .put("call_id","chat-$calls").put("arguments",args.toString()))).toString()
            },progress={})
        assertEquals(5,calls)
        assertEquals(listOf(id),result.links)
        assertEquals("Share the prototype → Draft",requireNotNull(result.confirmation).detail)
        JournalStore.clear(context)
        val db=RecordingDatabase.get(context).readableDatabase
        assertEquals(1,JournalStore.blocks(db).size)
        assertTrue(JournalStore.messages(db).isEmpty())
    }

    @Test fun followAutomaticReferenceAndBacklinkInCompose() {
        val current = runBlocking {
            val db = RecordingDatabase.get(context).writableDatabase
            val first = JournalStore.saveBlock(context,null,1000,EntryDraft("Discuss prototype","Original discussion"),null)
            val last = JournalStore.saveBlock(context,null,86401000,EntryDraft("Approve prototype","Final decision"),null)
            BlockLinks.commit(context,BlockLinks.next(db)!!,setOf(BlockLink(last,first)))
            last
        }
        val model = JournalChatModel()
        ui.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                AdmhTheme { JournalApp(false,false,current,{}, {},model) }
            }
        }
        waitFor(appText(R.string.j_refs))
        ui.onNodeWithText("Discuss prototype").performClick()
        waitFor("Original discussion")
        waitFor(appText(R.string.j_backlinks))
        ui.onNodeWithText("Approve prototype").performClick()
        waitFor("Final decision")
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
        waitFor("Meet Lin")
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
        ui.onNodeWithContentDescription(appText(R.string.j_search)).performClick()
        ui.onNode(hasSetTextAction()).performTextInput("ADMH")
        ui.onNode(hasSetTextAction()).performImeAction()
        val entity = hasText("ADMH") and !hasSetTextAction()
        ui.waitUntil(6000) { ui.onAllNodes(entity).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(entity).performClick()
        waitFor(appText(R.string.j_pages))
        waitFor("Discuss ADMH")
        ui.onNodeWithText("Discuss ADMH").performClick()
        waitFor(appText(R.string.j_detail))
        ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
        waitFor("Discuss ADMH")
        ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("ADMH")
        ui.onNodeWithContentDescription(appText(R.string.back)).performClick()
        waitFor("Discuss ADMH")
        ui.onNodeWithText(appText(R.string.j_chat)).performClick()
        waitFor(appText(R.string.j_guide))
    }
}
