package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalEntityBatchTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(),"entity-batch-").toFile()
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
        override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences(root.name,mode)
    }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private fun page(name: String, description: String = "") = fixturePage(context,name,description)
    private fun segment(id: String, at: Long, text: String) = MemorySegment(id,"s",at,at+100,text)
    private val config = AiConfig(model="replay-only")

    private fun call(id: Int, name: String, args: JSONObject) = JSONObject().put("status","completed")
        .put("output",JSONArray().put(JSONObject().put("type","function_call").put("name",name)
            .put("call_id","test-$id").put("arguments",args.toString()))).toString()

    @After fun clean() {
        RecordingDatabase.get(context).close()
        app.deleteSharedPreferences(root.name)
        root.deleteRecursively()
    }

    @Test fun automaticLookupRequiresDisambiguationAndKeepsTheTranscriptAndUndoHistory() = runBlocking {
        val id = page("冯德莱恩","欧盟委员会主席")
        val second = page("林澈")
        val row = segment("r",1000,"欧盟委员会主席彭德莱恩发表讲话，林彻提到了这场讲话")
        MemoryStore.save(context,row)
        val payload = JSONObject("""{"blocks":[{"title":"欧盟委员会主席的讲话","body":"林澈提到冯德莱恩",
            "kind":"note","parent":-1,"sources":["r"],"pages":[],"category_ids":[],"people":["彭德莱恩","林彻"]}],"page_descriptions":[]}""")
        var calls = 0
        var schema = ""
        var instructions = ""
        JournalAgent.organize(context,3000,config,{}) { _,_,body ->
            val tools = body.getJSONArray("tools").toString()
            assertTrue(tools.contains("lookup_entities"))
            val input = body.getJSONArray("input")
            if (calls == 0) {
                schema = tools
                instructions = body.getString("instructions")
            }
            assertEquals(schema,tools)
            assertEquals(instructions,body.getString("instructions"))
            assertTrue(instructions.contains("禁止添加任何免责声明"))
            assertFalse(instructions.contains(row.text))
            when (++calls) {
                1 -> call(calls,"organize_journal",payload)
                2 -> {
                    val error = input.getJSONObject(input.length()-1).getString("output")
                    assertTrue(error,error.contains("彭德莱恩") && error.contains("林彻"))
                    call(calls,"lookup_entities",JSONObject("""{"names":["彭德莱恩","林彻"]}"""))
                }
                else -> {
                    val response = JSONObject(input.getJSONObject(input.length()-1).getString("output"))
                    val results = response.getJSONArray("matches")
                    assertEquals(id,results.getJSONObject(0).getJSONArray("page_ids").getString(0))
                    assertEquals(second,results.getJSONObject(1).getJSONArray("page_ids").getString(0))
                    payload.getJSONArray("blocks").getJSONObject(0).put("entities",JSONArray()
                        .put(EntityDecision("彭德莱恩","冯德莱恩",id,setOf(row.id),true).json())
                        .put(EntityDecision("林彻","林澈",second,setOf(row.id),true).json()))
                    call(calls,"organize_journal",payload)
                }
            }
        }
        assertEquals(3,calls)
        assertEquals(row.text,MemoryStore.read(db,row.id)?.text)
        assertEquals(setOf(id,second),JournalStore.blocks(db).single().pages)
        assertEquals(2,JournalStore.pages(db,true).size)
        val record = JournalHistory.list(db,0).single()
        assertEquals("彭德莱恩",record.scope.aliasName)
        assertEquals(id,JournalStore.entityCatalog(db).exact("彭德莱恩")?.id)
        assertNull(JournalStore.entityCatalog(db).exact("林彻"))
        JournalHistory.undo(record,"撤销").apply(context)
        assertNull(JournalStore.entityCatalog(db).exact("彭德莱恩"))
        assertEquals(setOf(id,second),JournalStore.blocks(db).single().pages)
        val again = segment("again",2000,row.text)
        MemoryStore.save(context,again)
        JournalStore.commit(context,listOf(again),listOf(EntryDraft("讲话",sources=setOf(again.id),
            entities=listOf(EntityDecision("彭德莱恩","冯德莱恩",id,setOf(again.id),true)))))
        assertNull(JournalStore.entityCatalog(db).exact("彭德莱恩"))
        assertEquals(2,JournalStore.blocks(db,page=id).size)
    }

    @Test fun fullCatalogLookupCanRevealAnUnlinkedPageWithoutSendingTheCatalog() = runBlocking {
        val id = page("卡娅·卡拉斯","外交事务")
        repeat(55) { page("欧洲事务$it","欧洲讨论") }
        val catalog = JournalStore.entityCatalog(db)
        val lookup = EntityLookup(catalog,catalog.select("欧洲讨论"))
        assertEquals(50,lookup.pages.size)
        assertFalse(lookup.pages.any { it.id == id })
        val source = segment("m",1000,"欧洲讨论卡雅卡拉斯的发言")
        val decision = EntityDecision("卡雅卡拉斯","卡娅·卡拉斯",id,setOf("m"),false)
        val item = JSONObject("""{"title":"发言","body":"","kind":"note","pages":[],"sources":["m"],
            "category_ids":[],"people":["卡雅卡拉斯"],"parent":-1}""").put("entities",JSONArray().put(decision.json()))
        val output = JSONObject().put("blocks",JSONArray().put(item))
        assertTrue(runCatching { JournalAgent.parse(output,listOf(source),lookup.pages) }.isFailure)
        val result = lookup.tool(context).second.execute(JSONObject("""{"names":["卡雅卡拉斯","卡拉斯"]}"""))
        assertEquals(1,result.getJSONArray("pages").length())
        val drafts = JournalAgent.parse(output,listOf(source),lookup.pages)
        MemoryStore.save(context,source)
        JournalStore.commit(context,listOf(source),drafts,expected=catalog)
        assertEquals(setOf(id),JournalStore.blocks(db).single().pages)
        assertEquals(56,JournalStore.pages(db,true).size)
    }

    @Test fun siblingTopicsCanMakeDifferentDecisionsAboutOneSharedSource() = runBlocking {
        val person = page("小林")
        val speech = segment("shared",1000,"讨论版本，小林负责发版")
        MemoryStore.save(context,speech)
        val ids = setOf(speech.id)
        JournalStore.commit(context,listOf(speech),listOf(
            EntryDraft("讨论",sources=ids),
            EntryDraft("讨论版本",sources=ids,parentIndex=0),
            EntryDraft("小林负责发版",sources=ids,parentIndex=0,pages=setOf(person))))
        val root = EventReviewStore.next(db).single().id
        val original = JournalStore.blocks(db,parent=root).associateBy { it.title }
        val excluded = original.getValue("讨论版本").id
        val linked = original.getValue("小林负责发版").id
        db.execSQL("INSERT INTO block_page VALUES(?,?,'excluded')",arrayOf(excluded,person))
        val topics = listOf(
            ReviewedTopic("小林负责发版","",ids,setOf("小林"),listOf(EntityDecision("小林","小林",person,ids,false))),
            ReviewedTopic("讨论版本","",ids))
        EventReviewStore.commit(context,EventReviewStore.snapshot(db,EventReviewStore.next(db)),
            listOf(ReviewedEvent(listOf(root),"讨论","",topics)))
        val result = JournalStore.blocks(db,parent=root).associateBy { it.id }
        assertEquals("小林负责发版",result.getValue(linked).title)
        assertEquals(setOf(person),result.getValue(linked).pages)
        assertTrue(result.getValue(excluded).pages.isEmpty())
        db.execSQL("INSERT INTO event_review VALUES(?,1000,1500,1000,1000)",arrayOf(root))
        EventReviewStore.commit(context,EventReviewStore.snapshot(db,EventReviewStore.next(db)),
            listOf(ReviewedEvent(listOf(root),"讨论","",topics.take(1))))
        assertEquals(setOf(person),JournalStore.blocks(db,id=linked).single().pages)
    }

    @Test fun reviewLinksOnlyDirectTopicsIncludingCanonicalNamesAndProtectsUserChoices() = runBlocking {
        val project = page("AdsGo")
        val city = page("西安")
        val film = page("蜘蛛侠3")
        val hero = page("彼得·帕克")
        val dream = page("盗梦空间")
        val person = page("卓明")
        val excluded = page("优化看板")
        db.execSQL("INSERT INTO page_alias VALUES(?,?,?)",arrayOf<Any>(hero,"蜘蛛侠",1L))
        val rows = listOf(segment("a",1000,"卓明讨论 AdsGo 优化看板指标与优先级"),
            segment("b",2000,"西安限行时段、尾号及适用车辆"),
            segment("c",3000,"聊到蜘蛛侠3的结尾"), segment("d",4000,"讨论刀梦空间结尾的解读"),
            segment("e",5000,"下一步再安排开会"))
        MemoryStore.saveSegments(context,rows)
        JournalStore.commit(context,rows,listOf(
            EntryDraft("讨论",pages=setOf(project,city,film,hero,dream,person,excluded),sources=rows.mapTo(hashSetOf()) { it.id }),
            EntryDraft("原议题",pages=setOf(person),parentIndex=0,sources=setOf("a"))
        ))
        val original = JournalStore.blocks(db).single { it.parent != null }
        db.execSQL("UPDATE block_page SET origin='confirmed' WHERE block_id=? AND page_id=?",arrayOf(original.id,person))
        db.execSQL("INSERT INTO block_page VALUES(?,?,'excluded')",arrayOf(original.id,excluded))
        val response = JSONObject("""{"events":[{"roots":[0],"title":"讨论","body":"","category_ids":[],"people":[],
            "topics":[{"title":"AdsGo 优化看板指标","body":"","sources":[0],"category_ids":[],"people":[]},
            {"title":"西安限行时段","body":"","sources":[1],"category_ids":[],"people":[]},
            {"title":"《蜘蛛侠3》的结尾","body":"","sources":[2],"category_ids":[],"people":["蜘蛛侠"]},
            {"title":"《盗梦空间》结尾的解读","body":"","sources":[3],"category_ids":[],"people":[]},
            {"title":"安排开会","body":"","sources":[4],"category_ids":[],"people":[]}]}]}""")
        response.getJSONArray("events").getJSONObject(0).put("entities",
            JSONArray().put(EntityDecision("刀梦空间","盗梦空间",dream,setOf("d"),false).json()))
        EventReview.run(context,5000+REVIEW_IDLE_MS+1000,config,{}, {}) { _,_,request ->
            assertTrue(request.getJSONArray("tools").toString().contains("lookup_entities"))
            val content = request.getJSONArray("input").toString()
            assertTrue(content.contains("excluded_page_ids") && content.contains(project) && content.contains(dream))
            call(1,"review_events",response)
        }
        val topics = JournalStore.blocks(db).filter { it.parent != null }.sortedBy { it.at }
        assertEquals(listOf(setOf(project,person),setOf(city),setOf(film),setOf(dream),emptySet<String>()),
            topics.map { it.pages })
        assertEquals(original.id,topics.first().id)
        val origins = db.rawQuery("SELECT page_id,origin FROM block_page WHERE block_id=?",arrayOf(original.id)).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0),c.getString(1)) }
        }
        assertEquals("confirmed",origins[person])
        assertEquals("excluded",origins[excluded])
        assertNull(JournalStore.entityCatalog(db).exact("刀梦空间"))
        assertTrue(EventReviewStore.next(db).isEmpty())
    }

    @Test fun batchCorrectionsAreOrderIndependentAndUncertainPeopleStayUnlinked() = runBlocking {
        val project = page("Luna")
        db.execSQL("INSERT INTO page_alias VALUES(?,?,?)",arrayOf<Any>(project,"露娜",1L))
        page("保罗·范霍文","导演")
        val row = segment("s",1000,"讨论露 娜项目，又聊到刀梦空间，保罗的身份还不清楚，律师提到了孩子们")
        MemoryStore.save(context,row)
        val s = setOf(row.id)
        JournalStore.commit(context,listOf(row),listOf(
            EntryDraft("电影",sources=s,newPages=setOf("刀梦空间"),people=setOf("娜","保罗","律师","孩子们")),
            EntryDraft("盗梦空间",sources=s,newPages=setOf("露娜"),entities=listOf(
                EntityDecision("刀梦空间","盗梦空间","",s,false),EntityDecision("保罗","","",s,false)))
        ), mapOf("盗梦空间" to "电影"))
        val pages = JournalStore.pages(db,true).associateBy { it.name }
        assertEquals(setOf("Luna","保罗·范霍文","盗梦空间"),pages.keys)
        assertEquals(2,pages.getValue("盗梦空间").count)
        assertEquals("电影",pages.getValue("盗梦空间").description)
        assertEquals(0,pages.getValue("保罗·范霍文").count)
        assertEquals(1,pages.getValue("Luna").count)
        assertEquals(row.text,MemoryStore.read(db,row.id)?.text)
    }

    @Test fun unresolvedNamesDoNotBlockTheBatchOrCreatePagesAndExplicitAliasesAreReversible() = runBlocking {
        page("保罗·范霍文","导演")
        val row = segment("a",1000,"保罗谈到迪克森堡又名迪克森保的由来，小林负责记录")
        MemoryStore.save(context,row)
        val output = JSONObject("""{"blocks":[{"title":"地名由来","body":"小林负责记录","kind":"note",
            "pages":[],"sources":["a"],"category_ids":[],"people":["保罗","小林"],"parent":-1}],"page_descriptions":[]}""")
        output.getJSONArray("blocks").getJSONObject(0).put("entities",JSONArray()
            .put(EntityDecision("迪克森保","迪克森堡","",setOf(row.id),true).json()))
        var calls = 0
        JournalAgent.organize(context,3000,config,{}) { _,_,_ -> call(++calls,"organize_journal",output) }
        assertEquals(2,calls)
        assertTrue(JournalStore.pending(db,3000,1).isEmpty())
        val catalog = JournalStore.entityCatalog(db)
        assertNull(catalog.exact("保罗"))
        val fort = requireNotNull(catalog.exact("迪克森堡"))
        assertEquals(fort,catalog.exact("迪克森保"))
        assertEquals(setOf(fort.id,catalog.exact("小林")!!.id),JournalStore.blocks(db).single().pages)
        JournalHistory.undo(JournalHistory.list(db,0).single(),"撤销").apply(context)
        assertNull(JournalStore.entityCatalog(db).exact("迪克森保"))
        assertEquals(fort.id,JournalStore.entityCatalog(db).exact("迪克森堡")?.id)
    }

    @Test fun stalePageOwnershipRollsBackPendingAndOlderEvidenceDoesNotEraseNewerDescription() = runBlocking {
        val id = page("星河","当前进展")
        val row = segment("a",3000,"星河项目确认上线")
        MemoryStore.save(context,row)
        val expected = JournalStore.entityCatalog(db)
        db.execSQL("UPDATE page SET name='星河项目' WHERE id=?",arrayOf(id))
        val draft = EntryDraft("上线",pages=setOf(id),sources=setOf("a"))
        assertTrue(runCatching { JournalStore.commit(context,listOf(row),listOf(draft),expected=expected) }.isFailure)
        assertEquals("a",JournalStore.pending(db,5000,1).single().id)
        assertTrue(JournalStore.blocks(db).isEmpty())
        val fresh = JournalStore.entityCatalog(db)
        page("独立活动")
        JournalStore.commit(context,listOf(row),listOf(draft),expected=fresh)
        val earlier = segment("b",1000,"星河项目讨论立项")
        MemoryStore.save(context,earlier)
        JournalStore.commit(context,listOf(earlier),listOf(EntryDraft("立项",pages=setOf(id),sources=setOf("b"))),
            mapOf("星河项目" to "立项阶段"))
        assertEquals("当前进展",JournalStore.entityCatalog(db).byId.getValue(id).description)
        assertEquals(2,JournalStore.blocks(db,page=id).size)
    }
}
