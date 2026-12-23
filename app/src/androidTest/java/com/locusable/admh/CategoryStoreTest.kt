package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.ui.memory.shouldAutoApply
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

internal fun SQLiteDatabase.createJournalBeforeCategories() {
    execSQL("""CREATE TABLE block(id TEXT PRIMARY KEY NOT NULL,occurred_at INTEGER NOT NULL,
        kind TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,parent_id TEXT REFERENCES block(id) ON DELETE SET NULL,
        value TEXT NOT NULL DEFAULT '',unit TEXT NOT NULL DEFAULT '',done INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)""")
    createJournalRelations()
}

@RunWith(AndroidJUnit4::class)
class CategoryStoreTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(),"categories-").toFile()
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private fun categories() = JournalCategories.list(db)
    private fun links(id: String) = JournalCategories.links(db,listOf(id))[id].orEmpty()
    private fun block(id: String) = JournalStore.blocks(db,id=id).single()
    private suspend fun undo() = JournalHistory.undo(JournalHistory.list(db,0).first(),"撤销").apply(context)

    @After fun clean() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    @Test fun groupedEntriesKeepTheTitleAndBodySpecifiedByTheCategory() {
        val source = MemorySegment("s","session",1,2,"备用钥匙放在玄关第二个抽屉")
        val draft = EntryDraft("备用钥匙","玄关第二个抽屉",sources=setOf(source.id),
            categories=setOf("items"),change=EventChange(group=1,eventTitle="周末整理"))
        fun plan(vararg rows: EntryDraft) = EventPlanner.plan(rows.toList(),listOf(source),emptyMap())
        assertEquals(draft,plan(draft).single())
        val other = draft.copy(title="书房整理",categories=emptySet())
        val group = plan(draft,other)
        assertEquals("周末整理",group.first().title)
        assertEquals(draft.copy(parentIndex=0),group[1])
        assertEquals("书房整理",group[2].title)
    }

    @Test fun upgradeFromElevenRetiresReviewWithoutLosingEditsOrUndo() = runBlocking {
        val id = JournalStore.saveBlock(context,null,1000,EntryDraft("出发"),null)
        JournalStore.saveBlock(context,block(id),1000,EntryDraft("返程"),null,"修改标题")
        db.execSQL("CREATE TABLE event_review(root_id TEXT PRIMARY KEY REFERENCES block(record_key) ON DELETE CASCADE)")
        db.execSQL("INSERT INTO event_review VALUES(?)",arrayOf(id))
        db.execSQL("CREATE TABLE journal_text_edit(block_id TEXT,change_id INTEGER)")
        db.execSQL("""INSERT INTO journal_checkpoint(fingerprint,created_at,result) VALUES('review',1,'{"events":[]}'),('links',1,'{"links":[]}')""")
        db.rawQuery("SELECT id,previous,applied FROM journal_change",null).use { cursor ->
            assertTrue(cursor.moveToFirst())
            fun legacy(column: Int) = JSONObject(cursor.getString(column)).put("event_review",JSONArray()).toString()
            db.execSQL("UPDATE journal_change SET previous=?,applied=? WHERE id=?",
                arrayOf<Any>(legacy(1),legacy(2),cursor.getLong(0)))
        }
        db.execSQL("DROP TABLE journal_retry")
        db.execSQL("DROP TABLE journal_snapshot")
        db.version = 11
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals(0,db.rawQuery("SELECT name FROM sqlite_master WHERE name IN ('event_review','journal_text_edit')",null).use { it.count })
        assertEquals("links",db.compileStatement("SELECT group_concat(fingerprint) FROM journal_checkpoint").use { it.simpleQueryForString() })
        assertEquals("返程",block(id).title)
        undo()
        assertEquals("出发",block(id).title)
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun upgradeFromTenConvertsItemsAndRemovesRetiredEntries() {
        val file = File(AppStorage.directory(context,"memory"),"journal.db")
        SQLiteDatabase.openOrCreateDatabase(file,null).use { old ->
            old.createMemoryTables()
            old.createJournalBeforeCategories()
            old.createBlockLinking()
            old.createJournalAssistant()
            old.execSQL("""INSERT INTO block(id,occurred_at,kind,title,body,parent_id,value,unit,done) VALUES
                ('root',1,'note','整理书房','原文',NULL,'','',0),
                ('card',2,'item','读卡器','出门带上','root','第二个抽屉','',0),
                ('key',3,'item','钥匙','在柜子里',NULL,'柜子','',0),
                ('weight',4,'measurement','称重','',NULL,'60','kg',0),
                ('lunch',5,'ledger','午餐','',NULL,'-20','CNY',0),
                ('task',6,'todo','取餐','','lunch','','',1)""")
            old.execSQL("INSERT INTO block_reference VALUES('root','card',0),('root','weight',1)")
            old.version=10
        }
        assertEquals(RecordingDatabase.VERSION,db.version)
        val category = categories().single()
        assertEquals(appText(R.string.cat_items),category.name)
        assertEquals(setOf("card","key"),JournalStore.blocks(db,category=category.id).map { it.id }.toSet())
        assertEquals("第二个抽屉\n出门带上",block("card").body)
        assertEquals("在柜子里",block("key").body)
        assertEquals("root",block("card").parent)
        assertEquals(listOf("card"),JournalStore.related(db,"root",false).keys.toList())
        assertTrue(block("task").done)
        assertNull(block("task").parent)
        assertEquals(listOf("todo","note","note","note"),JournalStore.blocks(db).map { it.kind })
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun classificationAndDeletionAreReversibleWithoutLosingNotes() = runBlocking {
        val items=categories().single()
        val id=JournalStore.saveBlock(context,null,100,EntryDraft("读卡器","抽屉",categories=setOf(items.id)),null)
        val old=block(id)
        val pending=JournalCategories.delete(context,categories(),items)
        JournalCategories.adjust(context,categories(),old,links(id),emptySet()).apply(context)
        assertTrue(runCatching { pending.apply(context) }.isFailure)
        assertEquals("excluded",links(id)[items.id])
        assertTrue(JournalStore.blocks(db,category=items.id,latestPerSubject=true).isEmpty())
        JournalCategories.adjust(context,categories(),old,links(id),setOf(items.id)).apply(context)
        JournalCategories.delete(context,categories(),items).apply(context)
        assertEquals(old,block(id))
        assertTrue(categories().isEmpty())
        assertTrue(links(id).isEmpty())
        undo()
        assertEquals(items,categories().single())
        assertEquals("confirmed",links(id)[items.id])
        assertEquals(old,block(id))
    }

    @Test fun renamingCategoryKeepsManualExclusions() = runBlocking {
        val category=categories().single()
        val rows=listOf(MemorySegment("a","s",1000,1500,"读卡器在书房"))
        MemoryStore.saveSegments(context,rows)
        JournalStore.commit(context,rows,listOf(EntryDraft("读卡器","书房",
            sources=setOf("a"),categories=setOf(category.id))))
        val note=JournalStore.blocks(db).single()
        JournalCategories.adjust(context,categories(),note,links(note.id),emptySet()).apply(context)
        JournalCategories.save(context,categories(),category,"位置","具体位置","pin").apply(context)
        assertEquals("excluded",links(note.id)[category.id])
        assertTrue(JournalStore.blocks(db,category=category.id).isEmpty())
        assertEquals(listOf("a"),JournalStore.sourceIds(db,note.id))
    }

    @Test fun chatUsesReadThenPlanAndCanEditReorderAssignAndRemove() = runBlocking {
        val id=JournalStore.saveBlock(context,null,100,EntryDraft("新项目","下周讨论"),null)
        val read=mutableMapOf<String,JournalBlock>()
        val turn=JournalTurn("创建并整理工作分类", true)
        val actions=JournalChangeTools(context,turn.question,read,emptyMap()) {}
        val handlers = journalTools(context,ConversationTime(ZonedDateTime.now()),read,
            mutableMapOf(),mutableMapOf(),actions,turn) {}
        val policy = JournalWritePolicy(turn, read, emptyMap()) { true }
        val catalog = JournalToolCatalog(policy.guard(handlers)) {}
        suspend fun call(name: String, args: JSONObject=JSONObject()): JSONObject {
            val tool=catalog.tools.getValue(name)
            JsonSchema.validate(name,tool.schema,args,"args")
            return tool.execute(args)
        }
        suspend fun prepare(name: String, args: JSONObject): JournalProposal {
            val id = call(name,args).getString("action_id")
            val plan = requireNotNull(actions.select(id))
            val answer = policy.validate(id, JournalAgent.Answer(name,emptyList(),confirmation=plan))
            assertTrue(answer.shouldAutoApply(true,true))
            assertFalse(answer.shouldAutoApply(false,false))
            return plan
        }
        suspend fun applyPlan(name: String, args: JSONObject) = prepare(name,args).apply(context)
        call("skill",JSONObject().put("name","categories"))
        assertTrue(catalog.available().containsAll(JournalToolRegistry.bySkill.getValue("categories")))
        val create=JSONObject().put("name","工作决策").put("description","项目的具体决定").put("icon_key","work")
        assertTrue(runCatching { call("create_category",create) }.isFailure)
        call("search_categories")
        assertTrue(runCatching { call("delete_category",JSONObject().put("category_id","todo")) }.isFailure)
        val icons = call("search_category_icons").getJSONArray("icons")
        assertTrue((0 until icons.length()).any { icons.getJSONObject(it).getString("icon_key") == "work" })
        val pending = prepare("create_category", create)
        assertEquals(1,categories().size)
        pending.apply(context)
        val category=categories().last()
        assertEquals("work",category.icon)
        val args=JSONObject().put("category_id",category.id)
        call("search_categories")
        val fields = catalog.tools.getValue("update_category").schema.getJSONObject("properties")
        assertEquals(setOf("category_id","name","description","icon_key"), fields.keys().asSequence().toSet())
        assertTrue(runCatching { call("update_category", args) }.isFailure)
        applyPlan("update_category",JSONObject(args.toString()).put("name","项目动态"))
        assertEquals(category.copy(name="项目动态"),categories().last())
        call("search_categories")
        applyPlan("reorder_categories",JSONObject().put("category_ids",JSONArray(categories().map { it.id }.reversed())))
        assertEquals(category.id,categories().first().id)
        call("search_categories")
        read[id]=block(id)
        call("read_entry_categories",JSONObject().put("block_id",id))
        applyPlan("set_entry_category",JSONObject().put("block_id",id).put("category_id",category.id).put("included",true))
        assertEquals(1,call("search_category_entries",args).getJSONArray("entries").length())
        call("read_entry_categories",JSONObject().put("block_id",id))
        applyPlan("set_entry_category",JSONObject().put("block_id",id).put("category_id",category.id).put("included",false))
        assertEquals(0,call("search_category_entries",args).getJSONArray("entries").length())
        applyPlan("delete_category",args)
        assertEquals(1,categories().size)
        assertEquals("新项目",block(id).title)
    }
}
