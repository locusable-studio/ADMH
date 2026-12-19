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
        val payload = eventOutput(JSONObject("""{"title":"欧盟委员会主席的讲话","body":"林澈提到冯德莱恩",
            "kind":"note","sources":["${LocalIds("S").code(row.id)}"],"pages":[],"category_ids":[],"people":["彭德莱恩","林彻"]}"""))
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
                    assertEquals(LocalIds("P").code(id),results.getJSONObject(0).getJSONArray("page_ids").getString(0))
                    assertEquals(LocalIds("P").code(second),results.getJSONObject(1).getJSONArray("page_ids").getString(0))
                    payload.getJSONArray("events").getJSONObject(0).getJSONArray("topics").getJSONObject(0).put("entities",JSONArray()
                        .put(EntityDecision("彭德莱恩","冯德莱恩",LocalIds("P").code(id),setOf(LocalIds("S").code(row.id)),true).json())
                        .put(EntityDecision("林彻","林澈",LocalIds("P").code(second),setOf(LocalIds("S").code(row.id)),true).json()))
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
        val output = eventOutput(item)
        assertTrue(runCatching { JournalAgent.parse(output,listOf(source),lookup.pages) }.isFailure)
        val result = lookup.tool(context).second.execute(JSONObject("""{"names":["卡雅卡拉斯","卡拉斯"]}"""))
        assertEquals(1,result.getJSONArray("pages").length())
        val drafts = JournalAgent.parse(output,listOf(source),lookup.pages)
        MemoryStore.save(context,source)
        JournalStore.commit(context,listOf(source),drafts,expected=catalog)
        assertEquals(setOf(id),JournalStore.blocks(db).single().pages)
        assertEquals(56,JournalStore.pages(db,true).size)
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
        val output = eventOutput(JSONObject("""{"title":"地名由来","body":"小林负责记录","kind":"note",
            "pages":[],"sources":["${LocalIds("S").code(row.id)}"],"category_ids":[],"people":["保罗","小林"]}"""))
        output.getJSONArray("events").getJSONObject(0).getJSONArray("topics").getJSONObject(0).put("entities",JSONArray()
            .put(EntityDecision("迪克森保","迪克森堡","",setOf(LocalIds("S").code(row.id)),true).json()))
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
