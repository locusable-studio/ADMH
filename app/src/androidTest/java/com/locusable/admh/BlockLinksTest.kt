package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import java.io.File
import java.nio.file.Files
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BlockLinksTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(),"links-").toFile()
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private val config = AiConfig(model="replay-only")
    private fun block(id: String) = JournalStore.blocks(db,id=id).single()
    private suspend fun note(at: Long, title: String, parent: String? = null) =
        JournalStore.saveBlock(context,null,at,EntryDraft(title),parent)
    private fun outgoing(id: String) = JournalStore.related(db,id,false).keys
    private fun incoming(id: String) = JournalStore.related(db,id,true).keys

    @After fun clean() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    private suspend fun link(vararg expected: Pair<String,String>) {
        val found = mutableSetOf<Pair<String,String>>()
        assertFalse(BlockLinker.run(context,config,{}) { _,_,request ->
            val content = JSONObject(request.getJSONArray("input").getJSONObject(0).getString("content"))
            val entries = content.getJSONArray("blocks")
            val columns = content.getJSONArray("columns")
            val titleColumn = (0 until columns.length()).first { columns.getString(it) == "title" }
            val titles = (0 until entries.length()).map(entries::getJSONArray).associate {
                it.getString(0) to it.getString(titleColumn)
            }
            val candidates = content.getJSONArray("candidates")
            val decisions = JSONArray()
            for (i in 0 until candidates.length()) {
                val row = candidates.getJSONObject(i)
                val source = row.getString("source")
                val options = row.getJSONArray("targets")
                val selected = JSONArray()
                for (j in 0 until options.length()) {
                    val target = options.getString(j)
                    val pair = titles.getValue(source) to titles.getValue(target)
                    if (pair in expected) {
                        found.add(pair)
                        selected.put(target)
                    }
                }
                decisions.put(JSONObject().put("source",source).put("targets",selected))
            }
            JSONObject().put("status","completed").put("output",JSONArray().put(JSONObject()
                .put("type","function_call").put("name","link_blocks").put("call_id","link-test")
                .put("arguments",JSONObject().put("links",decisions).toString()))).toString()
        })
        assertEquals(expected.toSet(),found)
    }

    @Test fun crossDayLinksAreSelectiveBidirectionalAndReadableInChat() = runBlocking {
        val first = note(1000,"讨论日记首页")
        val second = note(172801000,"决定日记首页改版")
        val third = note(345601000,"日记首页上线")
        val other = note(345602000,"日记首页字体调研")
        link("决定日记首页改版" to "讨论日记首页","日记首页上线" to "决定日记首页改版")
        assertEquals(setOf(second),incoming(first))
        assertEquals(setOf(first),outgoing(second))
        assertEquals(setOf(third),incoming(second))
        assertEquals(setOf(second),outgoing(third))
        assertTrue(outgoing(other).isEmpty())
        assertEquals(JournalLinkCounts(1,0,1),JournalStore.linkCounts(db,listOf(block(second)))[second])
        val detail = conversationTools(context,ConversationTime(ZonedDateTime.now()),mutableMapOf()) {}
            .getValue("read_journal").execute(JSONObject().put("id",second))
        assertEquals(first,detail.getJSONArray("references").getJSONObject(0).getString("id"))
        assertEquals(third,detail.getJSONArray("backlinks").getJSONObject(0).getString("id"))
        assertTrue(BlockLinker.run(context,config,{}) { _,_,_ -> error("already processed") })
    }

    @Test fun linkCountsMatchDetailByTimeAndCountEachPeerOnce() = runBlocking {
        val day = 86_400_000L
        val earlier = note(day,"此前")
        val root = note(2*day,"主记录")
        val topic = note(2*day,"子议题",root)
        val same = note(2*day,"同时")
        val later = note(3*day,"后续")
        fun connect(from: String, to: String) {
            db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)",arrayOf(from,to))
        }
        connect(earlier,topic)
        connect(topic,earlier)
        connect(same,topic)
        connect(topic,later)
        val counts = JournalStore.linkCounts(db,listOf(block(root),block(topic)))
        assertEquals(mapOf(topic to JournalLinkCounts(1,1,1)),counts)
        assertEquals(listOf(earlier,same,later),JournalStore.linkedEntries(db,topic).map { it.id })
    }

    @Test fun staleAndFailedRequestsLeaveWorkQueuedAndUndoRechecksBothEnds() = runBlocking {
        val a = note(1000,"讨论改期")
        val b = note(2000,"确认改期")
        val stale = BlockLinks.next(db)!!
        JournalStore.applyChanges(context,listOf(JournalChange(block(a),"提出改期")))
        BlockLinks.commit(context,stale,setOf(BlockLink(b,a)))
        assertTrue(outgoing(b).isEmpty())
        link("确认改期" to "提出改期")
        JournalHistory.undo(JournalHistory.list(db,0).first(),"undo").apply(context)
        assertEquals("讨论改期",block(a).title)
        JournalStore.applyChanges(context,listOf(JournalChange(block(a),"超市购物")))
        assertTrue(runCatching { BlockLinker.run(context,config,{}) { _,_,_ -> error("network") } }.isFailure)
        assertEquals(setOf(a),outgoing(b))
        link()
        assertTrue(incoming(a).isEmpty())
        assertTrue(outgoing(b).isEmpty())
        JournalHistory.undo(JournalHistory.list(db,0).first(),"undo").apply(context)
        link("确认改期" to "讨论改期")
        JournalStore.applyChanges(context,listOf(JournalChange(block(a),null)))
        assertTrue(outgoing(b).isEmpty())
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun editingAnOlderTargetRanksAllExistingAutomaticLinksTogether() = runBlocking {
        val targets = List(4) { note(1000L+it,"项目排期$it") }
        val fixed = note(2000,"排期依据")
        val latest = note(3000,"项目排期结果")
        db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)",arrayOf(latest,fixed))
        fun picked(indices: List<Int>) = indices.mapTo(mutableSetOf()) { BlockLink(latest,targets[it]) }
        BlockLinks.commit(context,BlockLinks.next(db)!!,picked(listOf(0,1,2)))
        JournalStore.applyChanges(context,listOf(JournalChange(block(targets.last()),"项目排期修订")))
        val batch = BlockLinks.next(db)!!
        assertEquals(listOf(targets.last()),batch.pending)
        val all = picked(targets.indices.toList())
        assertTrue(batch.candidates.containsAll(all))
        assertFalse(batch.candidates.contains(BlockLink(latest,fixed)))
        assertTrue(runCatching { BlockLinks.commit(context,batch,all) }.isFailure)
        BlockLinks.commit(context,batch,picked(listOf(0,2,3)))
        assertEquals(setOf(targets[0],targets[2],targets[3],fixed),outgoing(latest))
    }

    @Test fun chatPagesThroughBacklinksIndependentlyOfChildren() = runBlocking {
        val first = note(1000,"讨论排期")
        val later = List(13) { note(2000,"排期跟进 $it") }
        for (id in later) db.execSQL("INSERT INTO block_reference(source,target) VALUES(?,?)",arrayOf(id,first))
        val read = conversationTools(context,ConversationTime(ZonedDateTime.now()),mutableMapOf()) {}
            .getValue("read_journal")
        suspend fun page(offset: Int) = read.execute(JSONObject().put("id",first).put("offset",offset))
        val one = page(0)
        assertTrue(one.getBoolean("has_more"))
        assertEquals(10,one.getInt("next_offset"))
        val two = page(one.getInt("next_offset"))
        assertFalse(two.getBoolean("has_more"))
        assertEquals(13,two.getInt("next_offset"))
        assertEquals(later.sorted(),listOf(one,two).flatMap { response ->
            val rows = response.getJSONArray("backlinks")
            List(rows.length()) { rows.getJSONObject(it).getString("id") }
        })
    }

    @Test fun sameEventIsNotLinked() = runBlocking {
        val source = MemorySegment("m","room",1000,1200,"交付讨论")
        MemoryStore.save(context,source)
        JournalStore.commit(context,listOf(source),listOf(
            EntryDraft("交付讨论",sources=setOf("m")),
            EntryDraft("交付排期",sources=setOf("m"),parentIndex=0)))
        assertFalse(BlockLinker.run(context,config,{}) { _,_,_ -> error("same event") })
        assertNull(BlockLinks.next(db))
        note(90000000,"交付日期调整")
        link("交付日期调整" to "交付排期")
    }

    @Test fun upgradePreservesOldReferencesAndSchedulesHistory() = runBlocking {
        val file = File(AppStorage.directory(context,"memory"),"journal.db")
        SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.createMemoryTables()
            old.createJournalBeforeCategories()
            old.createJournalAssistant()
            for ((i,title) in listOf("讨论发版","决定发版","完成发版").withIndex())
                old.execSQL("INSERT INTO block(id,occurred_at,kind,title,body) VALUES(?,?,'note',?,'')",
                    arrayOf<Any>("b$i",1000L+i,title))
            old.execSQL("INSERT INTO block_reference VALUES('b1','b0')")
            old.version = 8
        }
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals(3,BlockLinks.next(db)!!.pending.size)
        val earlier = BlockLinks.next(db,limit=2)!!
        assertEquals(listOf("b0","b1"),earlier.pending)
        assertTrue(earlier.candidates.isEmpty())
        assertTrue(BlockLinks.commit(context,earlier,emptySet()))
        val newest = BlockLinks.next(db,limit=1)!!
        assertEquals(listOf("b2"),newest.pending)
        assertTrue(BlockLinks.commit(context,newest,setOf(BlockLink("b2","b1"))))
        assertTrue(BlockLinker.run(context,config,{}) { _,_,_ -> error("repeated historical pair") })
        assertEquals(setOf("b0"),outgoing("b1"))
        assertEquals(setOf("b1"),outgoing("b2"))
        JournalStore.applyChanges(context,listOf(JournalChange(block("b1"),"去超市")))
        link()
        assertEquals(setOf("b0"),outgoing("b1"))
        assertTrue(incoming("b1").isEmpty())
        assertNull(BlockLinks.next(db))
    }

    @Test fun versionNinePreservesHistoryAndQueuesOversizedLinkGroups() = runBlocking {
        val file = File(AppStorage.directory(context,"memory"),"journal.db")
        SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.createMemoryTables()
            old.createJournalBeforeCategories()
            old.createBlockLinking()
            old.createJournalAssistant()
            repeat(5) {
                old.execSQL("INSERT INTO block(id,occurred_at,kind,title,body) VALUES(?,?,'note',?,'')",
                    arrayOf<Any>("b$it",1000L+it,"项目排期$it"))
            }
            old.execSQL("DELETE FROM block_link_pending")
            repeat(4) { old.execSQL("INSERT INTO block_reference VALUES('b4',?,1)",arrayOf("b$it")) }
            fun snapshot(title: String, body: String) = JSONObject().put("block",JSONArray()
                .put(JSONArray(listOf("b4",1004,"note",title,body,JSONObject.NULL,"","",0,1)))).toString()
            old.execSQL("""INSERT INTO journal_change(created_at,label,scope,previous,applied,dangerous,undone_at)
                VALUES(1,'rename',?,?,?,0,NULL),(2,'replace',?,?,?,0,3)""",arrayOf(
                ChangeScope(setOf("b4")).encode(),snapshot("旧排期",""),snapshot("项目排期4",""),
                ChangeScope(setOf("b4")).encode(),snapshot("项目排期4",""),snapshot("项目排期4","旧正文")))
            old.version = 9
        }
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals(2,JournalHistory.list(db,0).size)
        val batch = BlockLinks.next(db)!!
        assertEquals(listOf("b4"),batch.pending)
        assertEquals(4,batch.previous.size)
        BlockLinks.commit(context,batch,setOf(BlockLink("b4","b3")))
        assertEquals(setOf("b3"),outgoing("b4"))
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun aSharedPageCanFindDistantEntriesAndAnEditCanCreateANewBacklink() = runBlocking {
        val page = fixturePage(context,"Atlas","")
        val a = JournalStore.saveBlock(context,null,1000,EntryDraft("讨论原型",pages=setOf(page)),null)
        repeat(70) { note(2000L+it,"日志$it") }
        val b = JournalStore.saveBlock(context,null,90000000,EntryDraft("定稿上线",pages=setOf(page)),null)
        val batch = BlockLinks.next(db,limit=1)!!
        assertEquals(setOf(BlockLink(b,a)),batch.candidates)
        BlockLinks.commit(context,batch,emptySet())
        assertTrue(outgoing(b).isEmpty())
        BlockLinks.commit(context,BlockLinks.next(db,limit=100)!!,emptySet())
        assertNull(BlockLinks.next(db))
        JournalStore.applyChanges(context,listOf(JournalChange(block(a),"讨论新版界面")))
        link("定稿上线" to "讨论新版界面")
        assertEquals(setOf(b),incoming(a))
    }

    @Test fun mergeRedirectsBothDirectionsAndRevalidatesAutomaticLinks() = runBlocking {
        val before = note(1000,"方案初稿")
        val a = note(2000,"方案讨论")
        val b = note(2100,"方案确定")
        val after = note(3000,"方案实施")
        link("方案实施" to "方案确定","方案确定" to "方案初稿","方案确定" to "方案讨论")
        JournalOrganization.organize(context,listOf(block(a),block(b)),
            listOf(EventGroup("方案会","",emptyList(),emptyList()))).apply(context)
        assertEquals(setOf(before),outgoing(a))
        assertEquals(setOf(after),incoming(a))
        link("方案实施" to "方案会")
        assertTrue(outgoing(a).isEmpty())
        assertEquals(setOf(after),incoming(a))
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }
}
