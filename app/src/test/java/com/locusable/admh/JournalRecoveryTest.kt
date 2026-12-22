package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.util.AtomicFile
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.ai.*
import com.locusable.admh.application.memory.*
import com.locusable.admh.capture.AmbientChunk
import com.locusable.admh.data.AppStorage
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.ui.memory.JournalChatModel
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
        assertEquals(32L,db.compileStatement("""SELECT count(*) FROM sqlite_master WHERE type='table'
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
                    val input = body.getJSONArray("input")
                    val last = input.getJSONObject(input.length() - 1)
                    val (name, args) = when (++step) {
                        1 -> "skill" to JSONObject().put("name", "categories")
                        2 -> "list_categories" to JSONObject()
                        3 -> if (update) {
                            val rows = JSONObject(last.getString("output")).getJSONArray("categories")
                            val id = rows.getJSONObject(rows.length() - 1).getString("category_id")
                            "update_category" to JSONObject().put("category_id", id).put("name", "跑步距离")
                        } else {
                            "create_category" to JSONObject().put("name", "跑步里程")
                                .put("description", "每次跑步的距离").put("icon_key", "heart")
                        }
                        4 -> "answer_journal" to JSONObject().put("answer", if (update) "跑步距离" else "跑步里程")
                            .put("proposal", "").put("links", JSONArray())
                            .put("confirmation_id", JSONObject(last.getString("output")).getString("confirmation_id"))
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
        old.onAutomationEnabled()
        assertNull(old.confirmation)
        assertEquals(initial, JournalCategories.list(db))
        assertNull(submit(true, true).confirmation)
        assertEquals(initial.size + 1, JournalCategories.list(db).size)
        val created = JournalCategories.list(db).last()
        assertEquals("跑步里程", created.name)
        assertNull(submit(true, true, update = true, stale = true).confirmation)
        val edited = created.copy(description = "户外跑步距离")
        assertEquals(edited, JournalCategories.list(db).last())
        assertNull(submit(true, true, update = true).confirmation)
        assertEquals(edited.copy(name = "跑步距离"), JournalCategories.list(db).last())
        assertEquals(3, JournalHistory.list(db, 0).size)
    }

    @Test fun automaticOperationsContinueAfterLinkingTwoEntriesWithoutASeparateDetailLookup() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context, true)
        for ((i,title) in listOf("林檎讨论原型","林檎发来样稿").withIndex()) {
            JournalStore.put(db, null, at + i, EntryDraft(title), null)
        }
        val read = JournalStore.blocks(db).associateBy { it.id }
        val turn = JournalTurn("提取两条日记中的实体并关联，然后记下周五开会", true)
        turn.planner {}.execute(JSONObject().put("tasks", JSONArray(listOf("提取两条日记中的实体并关联，", "然后记下周五开会"))))
        val model = JournalChatModel()
        val actions = JournalChangeTools(context, turn.current, read, emptyMap()) {}
        val policy = JournalWritePolicy(turn, read, emptyMap()) { true }
        val tools = policy.guard(actions.tools(ConversationTime(day)))
        val assignments = JSONArray()
        for (id in read.keys) {
            tools.getValue("extract_journal_entities").execute(JSONObject().put("block_id", id))
            assignments.put(JSONObject().put("block_id", id).put("entities", JSONArray().put(JSONObject().put("name", "林檎"))))
        }
        val result = tools.getValue("link_journal_entities").execute(JSONObject().put("assignments", assignments))
        val id = result.getString("confirmation_id")
        val answer = JournalAgent.Answer("林檎", emptyList(), "", null, emptyList(), emptyList(), actions.select(id))
        turn.runPending { active ->
            val first = active.index == 0
            val next = if (first) answer else answer.copy(text = "周五开会", proposal = "周五开会", confirmation = null)
            val checked = policy.validate(if (first) id else "", next)
            assertTrue(checked.autoApplyAllowed)
            model.handleAnswer(context, checked, autoApplyAtSend = active.autoApplyAtSend)
            assertNull(model.error)
            assertNull(model.confirmation)
            assertTrue(model.edits.isEmpty() && model.proposal.isEmpty() && model.choices.isEmpty())
            JournalTurn.Outcome("applied", next.text)
        }
        val entity = JournalStore.pages(db).single()
        assertEquals("林檎", entity.name)
        assertEquals(2, JournalStore.blocks(db).count { entity.id in it.pages })
        assertEquals(3, JournalStore.blocks(db).size)
    }

    @Test fun resumedAutomaticNoteSavesWithJustTheAnswerRequest() = runBlocking {
        JournalPermissions.setAutoApplyDangerous(context, true)
        val question = "查昨天的日记，然后记下周五开会"
        val previous = JournalTurn(question, true)
        previous.planner {}.execute(JSONObject().put("tasks", JSONArray(listOf("查昨天的日记，", "然后记下周五开会"))))
        previous.complete(JournalTurn.Outcome("answered", "ok"))
        val turn = JournalTurn.resume(question, previous.checkpoint(), true)
        var requests = 0
        val answer = JournalAgent.ask(context, question, AiConfig(model = "replay-only"), turn = turn,
            request = { _, _, _ ->
                assertEquals(1, ++requests)
                val args = JSONObject().put("task_number", 2).put("answer", "周五开会")
                    .put("proposal", "周五开会").put("links", JSONArray())
                val call = JSONObject().put("type", "function_call").put("name", "answer_journal")
                    .put("call_id", "note").put("arguments", args.toString())
                JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
            }, progress = {})
        val model = JournalChatModel()
        model.handleAnswer(context, answer, autoApplyAtSend = turn.autoApplyAtSend)
        assertNull(model.error)
        assertNull(model.confirmation)
        assertTrue(model.proposal.isEmpty())
        assertEquals("周五开会", JournalStore.blocks(db).single().title)
        assertEquals(1, JournalHistory.list(db, 0).size)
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
                        1 -> "answer_journal" to JSONObject().put("answer", "地址")
                            .put("links", JSONArray()).put("proposal", "地址在书房")
                        2 -> {
                            if (offline) throw IOException()
                            "new_note_intent" to JSONObject()
                                .put("task_number", 1).put("decision", "not_requested")
                        }
                        3 -> {
                            val input = body.getJSONArray("input")
                            assertTrue(JSONObject(input.getJSONObject(input.length()-1).getString("output")).has("error"))
                            "answer_journal" to JSONObject().put("answer", "找不到地址")
                                .put("links", JSONArray()).put("proposal", "")
                        }
                        else -> error("Unexpected retry")
                    }
                    val call = JSONObject().put("type", "function_call").put("name", name)
                        .put("call_id", "step-$step").put("arguments", args.toString())
                    JSONObject().put("status", "completed").put("output", JSONArray().put(call)).toString()
                }, progress = {})
            assertEquals(if (offline) 2 else 3, step)
            return JournalChatModel().also { it.handleAnswer(context, answer) }
        }
        assertTrue(submit(false).proposal.isEmpty())
        val failed = submit(true)
        assertEquals("地址在书房", failed.proposal)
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

    @Test fun alreadyMigratedSnapshotsStayLocalUntilExplicitlyRefreshed() = runBlocking {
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
        JournalStore.requestSummaryRefresh(context, date)
        assertTrue(JournalAgent.finishDueDays(context, {}, day.plusDays(1)) { _, rows -> rows.single().title })
        assertEquals("Film club", summaries().getJSONObject(0).getString("content"))
        assertEquals(0L, db.compileStatement("SELECT count(*) FROM journal_snapshot").simpleQueryForLong())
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
