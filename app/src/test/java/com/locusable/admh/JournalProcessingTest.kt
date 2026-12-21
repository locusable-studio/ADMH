package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import com.locusable.admh.ai.*
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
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
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = Application::class)
class JournalProcessingTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = File(app.filesDir, UUID.randomUUID().toString())
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private val day = ZonedDateTime.of(2026,12,10,10,0,0,0,ZoneOffset.UTC)
    private val at = day.toInstant().toEpochMilli()
    private val config = AiConfig(model = "offline")
    private val sizes = mutableListOf<Int>()
    private var calls = 0

    @Before fun setup() = AppLanguage.initialize(app)
    @After fun close() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    private fun seed(n: Int) {
        for (i in 1..n) db.execSQL("""INSERT INTO ambient_memory(id,session_id,started_at,ended_at,text)
            VALUES(?,'session',?,?,?)""", arrayOf<Any>("s$i",at+i*1000L,at+i*1000L+900,
            if (i == 1) "星河发布先给百分之五的用户" else "如果错误率超过百分之一就回滚"))
    }

    private fun count(table: String) = db.compileStatement("SELECT COUNT(*) FROM $table").simpleQueryForLong()

    private fun response(name: String, args: JSONObject): String {
        val call = JSONObject().put("type","function_call").put("call_id","call-${++calls}")
            .put("name",name).put("arguments",args.toString())
        return JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
    }

    private fun payload(body: JSONObject): JSONObject {
        val input = body.getJSONArray("input")
        val data = (0 until input.length()).map(input::getJSONObject).last { it.optString("role") == "user" }
        return JSONObject(data.getString("content"))
    }

    private fun segments(body: JSONObject) = payload(body).getJSONArray("segments")

    private fun topic(row: JSONObject, title: String) = JSONObject().put("title",title)
        .put("body",row.getString("text")).put("kind","note").put("pages",JSONArray())
        .put("people",JSONArray()).put("category_ids",JSONArray())
        .put("parent",-1)
        .put("sources",JSONArray().put(row.getString("id")))

    private fun result(blocks: JSONArray = JSONArray()) = JSONObject().put("blocks",blocks)
        .put("page_descriptions",JSONArray())

    private suspend fun organize(maxWorking: Int) = JournalAgent.organize(context,at+120000,config,{}) { _,_,body ->
        val rows = segments(body)
        sizes.add(rows.length())
        val args = result()
        if (rows.length() <= maxWorking) {
            val item = topic(rows.getJSONObject(0),"发布安排")
            for (i in 1 until rows.length()) item.getJSONArray("sources").put(rows.getJSONObject(i).getString("id"))
            args.getJSONArray("blocks").put(item)
        } else args.remove("blocks")
        response("organize_journal",args)
    }

    @Test fun fullCoverageUsesAtMostSixtySegmentsAndIdleIsFree() = runBlocking {
        seed(80)
        assertFalse(organize(80))
        assertFalse(organize(80))
        assertTrue(organize(80))
        assertEquals(listOf(60,20),sizes)
        assertEquals(2,calls)
        assertEquals(80L,count("block_source"))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun aCorrectionCannotEraseACandidateEvenAfterSchemaFailure() = runBlocking {
        seed(2)
        val failed = runCatching {
            JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
                val args = result()
                if (calls == 0) {
                    val item = topic(segments(body).getJSONObject(0),"发布范围")
                    item.remove("kind")
                    args.getJSONArray("blocks").put(item)
                }
                response("organize_journal",args)
            }
        }
        assertTrue(failed.exceptionOrNull() is IllegalStateException)
        assertEquals(2,calls)
        assertEquals(2L,count("journal_pending"))
        assertEquals(0L,count("journal_skipped"))
        assertEquals(0L,count("journal_checkpoint"))
        assertFalse(organize(2))
        assertEquals(2L,count("block_source"))
    }

    @Test fun replaySeesFiledEvidenceAndDoesNotMarkItSkipped() = runBlocking {
        seed(3)
        val rows = JournalStore.pending(db,Long.MAX_VALUE,3)
        val original = EntryDraft("回滚","错误率超过百分之一",sources=setOf("s2"))
        JournalStore.commit(context,rows,listOf(original))
        db.execSQL("DELETE FROM journal_skipped")
        db.execSQL("INSERT INTO journal_pending SELECT id,started_at FROM ambient_memory")
        assertFalse(organize(3))
        assertEquals(listOf(1),sizes)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val items = segments(body)
            assertEquals(2,items.length())
            val input = body.getJSONArray("input")
            val prior = (0 until input.length()).map { JSONObject(input.getJSONObject(it).getString("content")) }
                .single { it.has("existing_blocks") }.getJSONArray("existing_blocks")
            val old = (0 until prior.length()).map(prior::getJSONObject).single { it.has("current_sources") }
            assertEquals(items.getJSONObject(0).getString("id"),old.getJSONArray("current_sources").getString(0))
            response("organize_journal",result())
        })
        assertEquals(1L,count("journal_skipped"))
        assertEquals(0L,count("journal_pending"))
        assertEquals(2L,count("block"))
    }

    @Test fun aNewAspectCanContinueAnUngroupedNoteWithoutAnExtraParent() = runBlocking {
        seed(3)
        assertFalse(JournalAgent.organize(context,at+1999,config,{}) { _,_,body ->
            val item = topic(segments(body).getJSONObject(0),"星河发布")
            response("organize_journal",result(JSONArray().put(item)))
        })
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val input = body.getJSONArray("input")
            val prior = (0 until input.length()).map { JSONObject(input.getJSONObject(it).getString("content")) }
                .single { it.has("existing_blocks") }.getJSONArray("existing_blocks").getJSONObject(0)
            val item = topic(segments(body).getJSONObject(0),"回滚条件")
            item.put("continue_root",prior.getString("id"))
            response("organize_journal",result(JSONArray().put(item)))
        })
        val blocks = JournalStore.blocks(db)
        assertEquals(2,calls)
        assertEquals(2,blocks.size)
        assertEquals(blocks.single { it.title == "星河发布" }.id,blocks.single { it.title == "回滚条件" }.parent)
    }

    @Test fun reducedSizeSurvivesReopenAndEverySourceIsSaved() = runBlocking {
        seed(60)
        assertFalse(organize(1))
        RecordingDatabase.get(context).close()
        repeat(59) { assertFalse(organize(1)) }
        assertTrue(organize(1))
        assertEquals(70,calls)
        assertEquals(listOf(60,30,15,7,3), sizes.filter { it > 1 }.distinct())
        assertTrue(sizes.drop(17).all { it == 1 })
        assertEquals(0L,count("journal_pending"))
        assertEquals(0L,count("journal_batch_size"))
        assertEquals(60L,count("block_source"))
    }

    @Test fun aRejectedHeadSurvivesRestartAndRetriesAloneInOrder() = runBlocking {
        seed(8)
        assertFalse(organize(0))
        RecordingDatabase.get(context).close()
        val rejectedCalls = calls
        repeat(5) { assertTrue(organize(8)) }
        assertEquals(rejectedCalls,calls)
        assertEquals(1L,count("journal_retry"))
        assertEquals(8L,count("journal_pending"))
        assertEquals(0L,count("journal_skipped"))
        assertEquals(0L,count("block"))
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        assertFalse(organize(1))
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,JournalStore.blocks(db).single().id))
        assertEquals(0L,count("journal_retry"))
        assertEquals("s2",JournalStore.pending(db,Long.MAX_VALUE,90).first().id)
        while (!organize(8)) assertTrue(calls < 10)
        assertEquals(8L,count("block_source"))
    }

    @Test fun onlyTheDecisionIsSavedWithoutRequiringAnInventoryOfSkippedLines() = runBlocking {
        val rows = listOf("我们继续说吧","会议改到周五","那今天就到这里了").mapIndexed { i,text ->
            MemorySegment("s$i","session",at+i*1000,at+i*1000+500,text)
        }
        MemoryStore.saveSegments(context,rows)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val item = topic(segments(body).getJSONObject(1),"会议改期")
            response("organize_journal",result(JSONArray().put(item)))
        })
        val note = JournalStore.blocks(db).single()
        assertEquals("会议改到周五",note.body)
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,note.id))
        assertEquals(2L,count("journal_skipped"))
        assertEquals(3L,count("ambient_memory"))
        assertEquals(0L,count("journal_pending"))
        assertEquals(1,calls)
    }

    @Test fun evenRepeatedFailuresRemainEligibleForAutomaticRecovery() = runBlocking {
        seed(1)
        var now = at
        repeat(8) {
            JournalStore.deferSegment(context,"s1","limit",now)
            val next = db.compileStatement("SELECT retry_at FROM journal_retry").simpleQueryForLong()
            assertEquals(now + 30_000L,next)
            assertTrue(JournalStore.pending(db,Long.MAX_VALUE,1,next-1).isEmpty())
            assertEquals("s1",JournalStore.pending(db,Long.MAX_VALUE,1,next).single().id)
            assertEquals(next,JournalWork.nextRetry(db,now))
            now = next
        }
    }

    private suspend fun notes(grouped: Boolean, count: Int = 2) {
        seed(count)
        if (count == 3) db.execSQL("UPDATE ambient_memory SET text='周末约了牙医洗牙' WHERE id='s3'")
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val first = topic(rows.getJSONObject(0),"灰度范围")
            val second = topic(rows.getJSONObject(1),"回滚条件")
            val blocks = JSONArray()
            if (grouped) {
                val parent = topic(rows.getJSONObject(0),"星河发布").put("body","已确认灰度和回滚")
                parent.getJSONArray("sources").put(rows.getJSONObject(1).getString("id"))
                blocks.put(parent)
                first.put("parent",0)
                second.put("parent",0)
            }
            blocks.put(first).put(second)
            if (count == 3) blocks.put(topic(rows.getJSONObject(2),"牙医预约"))
            response("organize_journal",result(blocks))
        })
    }

    @Test fun onePassKeepsAspectsAndIndependentEventsWithTheirSources() = runBlocking {
        notes(grouped=true,count=3)
        val blocks = JournalStore.blocks(db)
        assertEquals(2,blocks.count { it.parent == null })
        val release = blocks.single { it.title == "星河发布" }
        assertEquals(setOf("灰度范围","回滚条件"),blocks.filter { it.parent == release.id }.map { it.title }.toSet())
        assertEquals(listOf("s1","s2"),JournalStore.sourceIds(db,release.id))
        assertEquals(listOf("s3"),JournalStore.sourceIds(db,blocks.single { it.title=="牙医预约" }.id))
        RecordingDatabase.get(context).close()
        repeat(3) { assertTrue(organize(0)) }
        assertEquals(1,calls)
    }

    @Test fun recordingChangesAndLongPausesDoNotSplitOrMergeEventsByTitle() = runBlocking {
        seed(3)
        db.execSQL("UPDATE ambient_memory SET text='周五开放一成' WHERE id='s2'")
        db.execSQL("UPDATE ambient_memory SET session_id='other',started_at=started_at+360000,ended_at=ended_at+360000 WHERE id='s3'")
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            assertEquals(3,rows.length())
            val release = topic(rows.getJSONObject(0),"星河发布").put("body","周五开放一成")
            release.getJSONArray("sources").put(rows.getJSONObject(1).getString("id"))
            val other = topic(rows.getJSONObject(2),"星河发布")
            response("organize_journal",result(JSONArray().put(release).put(other)))
        })
        assertEquals(1,calls)
        assertEquals(0L,count("journal_pending"))
        val blocks = JournalStore.blocks(db,ascending=true)
        assertEquals(2,blocks.size)
        assertEquals(listOf("s1","s2"),JournalStore.sourceIds(db,blocks.first().id))
        assertEquals(listOf("s3"),JournalStore.sourceIds(db,blocks.last().id))
    }

    @Test fun meetingContinuesAcrossBatchesWithoutDuplicatingRoots() = runBlocking {
        val first = MemorySegment("meeting-start","session",1000,1100,"开项目周会，先讨论上线")
        MemoryStore.save(context,first)
        JournalStore.commit(context,listOf(first),listOf(EntryDraft("项目周会","讨论上线",sources=setOf(first.id))))
        val root = JournalStore.blocks(db).single()
        JournalStore.saveBlock(context,null,1200,EntryDraft("私人笔记"),null)
        val next = MemorySegment("meeting-next","session",2000,2100,"周五上线。问卷月底截止")
        MemoryStore.save(context,next)
        fun entry(title: String, body: String) = JSONObject().put("title",title).put("body",body)
            .put("kind","note").put("parent",-1).put("pages",JSONArray()).put("people",JSONArray()).put("sources",JSONArray().put(next.id))
        val update = entry(root.title,"周五上线").put("merge_into",root.id)
        val topic = entry("问卷","月底截止").put("continue_root",root.id)
        JournalAgent.organize(context,3000,config,{}) { _,_,request ->
            val batch = payload(request)
            val existing = batch.getJSONArray("existing_blocks")
            assertEquals(1,existing.length())
            val id = existing.getJSONObject(0).getString("id")
            assertEquals(LocalIds("B").code(root.id),id)
            val source = batch.getJSONArray("segments").getJSONObject(0).getString("id")
            update.put("merge_into",id).put("sources",JSONArray().put(source))
            topic.put("continue_root",id).put("sources",JSONArray().put(source))
            response("organize_journal",JSONObject().put("blocks",JSONArray().put(update).put(topic))
                .put("page_descriptions",JSONArray()))
        }
        val blocks = JournalStore.blocks(db,recordedOnly=true)
        assertEquals(2,blocks.size)
        assertEquals("讨论上线\n周五上线",blocks.single { it.parent == null }.body)
        assertEquals(root.id,blocks.single { it.title == "问卷" }.parent)
        assertEquals(listOf(first.id,next.id),JournalStore.sourceIds(db,root.id))
        assertTrue(JournalStore.pending(db,3000,10).isEmpty())
        fun invalid(item: JSONObject) = runCatching {
            JournalAgent.parse(JSONObject().put("blocks",JSONArray().put(item)),listOf(next),emptyList(),mapOf(root.id to root))
        }.isFailure
        assertTrue(invalid(entry("补充","内容").put("merge_into","unknown")))
        assertTrue(invalid(entry("问卷","月底截止").put("continue_root",root.id).put("merge_into",root.id)))
        assertTrue(invalid(entry("问卷","月底截止").put("parent",0)))
        assertEquals(1,calls)
    }

    @Test fun contextAndSourcesFollowAnAspectAcrossThreeBatches() = runBlocking {
        val labels = listOf("星河发布","回滚条件","回滚条件")
        val words = listOf("星河新版周五先开放一成","错误率超百分之一就回滚","改成超过百分之二才回滚")
        val prefixes = mutableSetOf<String>()
        for (i in words.indices) {
            MemoryStore.save(context,MemorySegment("s$i","one",at+i*2000,at+i*2000+500,words[i]))
            assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
                assertEquals("background:organize_journal",body.getString("_usage_purpose"))
                prefixes.add(body.getString("instructions") + body.getJSONArray("tools"))
                val item = topic(segments(body).getJSONObject(0),labels[i])
                val prior = payload(body).getJSONArray("existing_blocks")
                assertEquals(i,prior.length())
                if (i > 0) {
                    val history = (0 until prior.length()).map(prior::getJSONObject)
                    val root = history.single { it.isNull("parent_id") }
                    assertEquals(labels.first(),root.getString("title"))
                    if (i == 1) item.put("continue_root",root.getString("id"))
                    else {
                        val child = history.single { it.getString("title") == labels[i] }
                        assertEquals(root.getString("id"),child.getString("parent_id"))
                        item.put("merge_into",child.getString("id"))
                    }
                }
                response("organize_journal",result(JSONArray().put(item)))
            })
        }
        val blocks = JournalStore.blocks(db)
        val parent = blocks.single { it.parent==null }
        assertEquals(1,blocks.count { it.parent==parent.id })
        assertEquals(words.first(),parent.body)
        assertEquals(listOf("s0"),JournalStore.sourceIds(db,parent.id))
        val rollback = blocks.single { it.title == "回滚条件" }
        assertEquals(listOf("s1","s2"),JournalStore.sourceIds(db,rollback.id))
        assertTrue(rollback.body.endsWith(words.last()))
        assertEquals(1,prefixes.size)
        assertEquals(3,calls)
    }

    @Test fun earlierDayArrivingDuringGenerationMustFinishFirst() = runBlocking {
        JournalStore.saveBlock(context,null,at,EntryDraft("今天"),null)
        assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(1)) { _,_ ->
            JournalStore.saveBlock(context,null,at-86400000,EntryDraft("昨天"),null)
            "今天"
        })
        assertEquals(0L,count("journal_summary"))
        val finished = mutableListOf<String>()
        assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(1)) { _,rows ->
            rows.single().title.also(finished::add)
        })
        assertEquals(listOf("昨天","今天"),finished)
    }

    @Test fun staleSummaryYieldsUntilAnotherPass() = runBlocking {
        val id = JournalStore.saveBlock(context,null,at,EntryDraft("会议"),null)
        assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(1)) { _,_ ->
            calls++
            db.execSQL("UPDATE block SET revision=revision+1 WHERE id=?",arrayOf(id))
            "过期"
        })
        assertEquals(1,calls)
        assertEquals(0L,count("journal_summary"))
        assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(1)) { _,_ -> "已更新" })
        assertEquals("已更新",db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString())
    }

    @Test fun irreducibleSummaryWaitsBeforeTheNextDay() = runBlocking {
        repeat(2) { JournalStore.saveBlock(context,null,at+it*86400000L,EntryDraft("会议$it"),null) }
        repeat(3) {
            assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(2)) { _,rows ->
                calls++
                if (rows.first().title == "会议0") throw OutputLimitException()
                "第二天"
            })
        }
        assertEquals(1,calls)
        assertEquals(0L,count("journal_summary"))
        assertTrue(count("journal_dirty") > 0)
        db.execSQL("UPDATE journal_backoff SET retry_at=0")
        val finished = mutableListOf<String>()
        assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(2)) { _,rows ->
            rows.single().title.also(finished::add)
        })
        assertEquals(listOf("会议0","会议1"),finished)
    }

    @Test fun failedLinksCoolDownInsteadOfReplayingTheQueue() = runBlocking {
        repeat(2) { JournalStore.saveBlock(context,null,at+it*1000L,EntryDraft("Release planning $it","Launch milestone"),null) }
        val pending = count("block_link_pending")
        repeat(3) {
            BlockLinker.run(context,config,{}) { _,_,_ ->
                response("link_blocks",JSONObject().put("links",JSONArray()))
            }
        }
        assertEquals(2,calls)
        assertEquals(pending,count("block_link_pending"))
    }

    @Test fun smallTalkAndAcknowledgementsNeedNoEntryOrRetry() = runBlocking {
        val rows = listOf("今天就先说到这里，大家辛苦了。","好的。","嗯。","谢谢。").mapIndexed { i,text ->
            MemorySegment("s$i","room",at+i*1000,at+i*1000+500,text)
        }
        MemoryStore.saveSegments(context,rows)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            assertEquals(1,segments(body).length())
            assertEquals(3,payload(body).getJSONArray("context_replies").length())
            val instructions = body.getString("instructions")
            assertTrue(instructions.contains("是否值得日后回看、查找或跟进"))
            assertFalse(instructions.contains("短句有事实就保留"))
            response("organize_journal",result())
        })
        RecordingDatabase.get(context).close()
        repeat(100) { assertTrue(organize(0)) }
        assertEquals(1,calls)
        assertEquals(4L,count("ambient_memory"))
        assertEquals(1L,count("journal_skipped"))
        assertEquals(0L,count("block"))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun lateEvidenceAfterSummary() = runBlocking {
        JournalStore.saveBlock(context,null,at-1000,EntryDraft("原计划"),null)
        suspend fun summarize() {
            assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(1)) { _,entries ->
                calls++
                entries.joinToString { it.title }
            })
        }
        summarize()
        seed(1)
        assertFalse(organize(1))
        summarize()
        val saved = db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString()
        println("late saved=$saved blocks=${count("block")} dirty=${count("journal_dirty")} calls=$calls")
        assertEquals(2L,count("block"))
        assertTrue(saved.contains("原计划") && saved.contains("发布安排"))
        summarize()
        assertEquals(3,calls)
    }

    @Test fun upgradeClearsObsoleteWaitsAndPreservesExistingJournalAndPendingEvidence() = runBlocking {
        seed(3)
        val row = MemoryStore.read(db,"s1")!!
        JournalStore.commit(context,listOf(row),listOf(EntryDraft("发布安排",sources=setOf(row.id))))
        val original = JournalStore.blocks(db).single()
        db.execSQL("CREATE TABLE journal_review(root_id TEXT PRIMARY KEY REFERENCES block(id) ON DELETE CASCADE)")
        db.execSQL("INSERT INTO journal_review VALUES(?)",arrayOf(original.id))
        db.execSQL("INSERT INTO journal_backoff VALUES('review',2,9999999999999),('provider',2,9999999999999)")
        db.execSQL("INSERT INTO journal_retry VALUES('s2',9999999999999,'limit')")
        db.version=16
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals(0L,count("journal_backoff"))
        assertEquals(0L,count("sqlite_master WHERE name='journal_review'"))
        assertEquals(original,JournalStore.blocks(db).single())
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,original.id))
        assertEquals("s2",JournalStore.pending(db,Long.MAX_VALUE,90).single().id)
        assertEquals(2L,count("journal_pending"))
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun dailyFanout() = runBlocking {
        for (n in listOf(16,512)) {
            val blocks = List(n) { JournalBlock("id$it",at+it,"note","事$it","内容$it",null,emptySet(),false,1) }
            var failed = 0
            var leaves = 0
            var merged = 0
            JournalAgent.writeSummary(MemoryDay(day.toLocalDate(),day.zone),blocks) { payload,_ ->
                val data=JSONObject(payload.getJSONObject(0).getString("content"))
                if (data.has("partial_summaries")) {
                    val parts = data.getJSONArray("partial_summaries")
                    val titles = List(parts.length()) { parts.getString(it) }.flatMap { it.lines() }
                        .map { JSONArray(it).getString(0) }
                    assertEquals(blocks.map { it.title },titles)
                    merged++
                    "已合并"
                }
                else if (data.getJSONArray("journal").length()>1) { failed++; throw OutputLimitException() }
                else { leaves++; "单条" }
            }
            println("daily n=$n calls=${failed+leaves+merged} failures=$failed leaves=$leaves merges=$merged")
            assertEquals(listOf(1,0,1),listOf(failed,leaves,merged))
        }
    }

    @Test fun costOfOneShortNote() = runBlocking { measureInput(1) }
    @Test fun costOfSixtyShortSegments() = runBlocking { measureInput(60) }

    private suspend fun measureInput(n: Int) {
        seed(n)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val input = JSONObject(body.toString()).apply { remove("_usage_purpose") }
            val total = ContextTokens.request(input)
            val instructions = ContextTokens.count(body.optString("instructions"))
            val tools = ContextTokens.count(body.getJSONArray("tools").toString())
            val rows = segments(body)
            val args = result()
            val item = topic(rows.getJSONObject(0),"灰度安排")
            for (i in 1 until rows.length()) item.getJSONArray("sources").put(rows.getJSONObject(i).getString("id"))
            args.getJSONArray("blocks").put(item)
            assertTrue(total < if (n == 1) 4812L else 8365L)
            println("cost n=$n totalInput=$total instructions=$instructions tools=$tools")
            response("organize_journal",args)
        })
        assertEquals(1,calls)
        assertEquals(0L,count("journal_pending"))
    }


    @Test fun anEarlierArrivalInvalidatesAnInFlightBatch() = runBlocking {
        seed(2)
        val batch = JournalStore.pending(db,Long.MAX_VALUE,10)
        val draft = EntryDraft("发布计划",sources=setOf("s1","s2"))
        assertTrue(runCatching { JournalStore.commit(context,batch.reversed(),listOf(draft)) }.isFailure)
        MemoryStore.save(context,MemorySegment("early","session",at,at+900,"发布前需要准备"))
        assertTrue(runCatching { JournalStore.commit(context,batch,listOf(draft)) }.isFailure)
        assertEquals(listOf("early","s1","s2"),JournalStore.pending(db,Long.MAX_VALUE,10).map { it.id })
        assertEquals(0L,count("block"))
    }

    @Test fun blockedHeadCannotBeOvertakenEvenByAnEarlierEndingRow() = runBlocking {
        seed(5)
        db.execSQL("UPDATE ambient_memory SET ended_at=? WHERE id='s1'",arrayOf(at+20000))
        assertTrue(JournalStore.pending(db,at+10000,90).isEmpty())
        var now = at+100000
        repeat(3) {
            JournalStore.deferSegment(context,"s1","repeated",now)
            now = db.compileStatement("SELECT retry_at FROM journal_retry").simpleQueryForLong()
            assertTrue(JournalStore.pending(db,Long.MAX_VALUE,90,now-1).isEmpty())
            assertEquals("s1",JournalStore.pending(db,Long.MAX_VALUE,90,now).single().id)
        }
        val second = MemoryStore.read(db,"s2")!!
        assertTrue(runCatching { JournalStore.commit(context,listOf(second),listOf(EntryDraft("b",sources=setOf("s2")))) }.isFailure)
        assertEquals(5L,count("journal_pending"))
    }

    @Test fun aCorrectionWaitsUntilTheOriginalPassageIsSaved() = runBlocking {
        val early = MemorySegment("early","one",at,at+500,"星河发布先开放一成")
        val later = MemorySegment("later","one",at+2000,at+2500,"星河发布改成先开放两成")
        MemoryStore.saveSegments(context,listOf(early,later))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,_ ->
            """{"status":"completed","output":[]}"""
        })
        assertEquals(1L,count("journal_retry"))
        assertEquals(2L,count("journal_pending"))
        assertTrue(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,_ -> error("Cannot skip the head") })
        assertTrue(runCatching { JournalStore.commit(context,listOf(later),emptyList()) }.isFailure)
        assertEquals(0L,count("block"))
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        for (row in listOf(early,later)) {
            assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
                val rows = segments(body)
                assertEquals(1,rows.length())
                assertEquals(row.text,rows.getJSONObject(0).getString("text"))
                val note = topic(rows.getJSONObject(0),"星河发布")
                if (row == later) {
                    val messages = body.getJSONArray("input")
                    val existing = (0 until messages.length()).map { JSONObject(messages.getJSONObject(it).getString("content")) }
                        .single { it.has("existing_blocks") }.getJSONArray("existing_blocks").getJSONObject(0)
                    assertEquals(early.text,existing.getString("body"))
                    note.put("merge_into",existing.getString("id"))
                }
                response("organize_journal",result(JSONArray().put(note)))
            })
        }
        val note = JournalStore.blocks(db).single()
        assertEquals(listOf(early.text,later.text),note.body.lines())
        assertEquals(listOf(early.id,later.id),JournalStore.sourceIds(db,note.id))
        assertEquals(0L,count("journal_retry"))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun networkFailuresDoNotCreateProviderDelays() {
        assertNull(serviceDelay(java.net.UnknownHostException()))
        assertNull(serviceDelay(javax.net.ssl.SSLException("offline")))
        assertNull(serviceDelay(AiHttpException(500,"offline")))
        assertEquals(30_000L,serviceDelay(AiHttpException(429,"busy",retryAfterMillis=30_000L)))
    }

    @Test fun serviceDelayUsesBothRetryAfterFormats() {
        assertEquals(120000L,retryAfterMillis("120"))
        assertEquals(60000L,retryAfterMillis("Thu, 1 Jan 1970 00:01:00 GMT",0))
        assertEquals(0L,retryAfterMillis("invalid"))
    }

    @Test fun repeatedOutputOverflowDoesNotProducePartialDiary() = runBlocking {
        val entries = List(50) { JournalBlock("id$it",at+it,"note","事项$it","细节$it",null,emptySet(),false,1) }
        val failure = runCatching {
            JournalAgent.writeSummary(MemoryDay(day.toLocalDate(),day.zone),entries) { _,_ ->
                calls++
                throw OutputLimitException()
            }
        }
        assertTrue(failure.exceptionOrNull() is OutputLimitException)
        assertEquals(2,calls)
    }

    @Test fun lateUpdatesRespectCutoffAndArchives() = runBlocking {
        val local = MemoryDay(day.toLocalDate(),java.time.ZoneId.systemDefault())
        val boundary = local.summaryTime.toInstant().toEpochMilli()
        db.execSQL("INSERT INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(local.start,local.end,"保留"))
        suspend fun insert(id: String, time: Long) {
            val row = MemorySegment(id,"room",time,time+100,"明天上午去参加发布会")
            MemoryStore.save(context,row)
            JournalStore.commit(context,listOf(row),listOf(EntryDraft("发布会",sources=setOf(id))))
            assertEquals("保留",db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString())
            assertEquals(0L,count("journal_dirty"))
        }
        insert("after",boundary)
        db.execSQL("INSERT INTO journal_snapshot VALUES(?)",arrayOf(local.start))
        insert("archived",boundary-1000)
        assertEquals(1L,count("journal_snapshot"))
    }

    @Test fun versionThirteenKeepsPendingWorkAndDoesNotRescanHistory() = runBlocking {
        seed(2)
        db.execSQL("DELETE FROM journal_pending WHERE memory_id='s1'")
        db.execSQL("DROP TRIGGER clear_block_link_pending_backoff")
        for (table in listOf("journal_backoff","journal_batch_size","journal_skipped"))
            db.execSQL("DROP TABLE $table")
        db.version = 13
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals(2L,count("ambient_memory"))
        assertEquals("s2",JournalStore.pending(db,Long.MAX_VALUE,90).single().id)
        assertFalse(organize(1))
        assertTrue(organize(1))
        assertEquals(1,calls)
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun lateShortReplyRemainsAvailableAsContextWithoutRequeuing() = runBlocking {
        val question = MemorySegment("q","one",at,at+800,"Should we release tonight?")
        val answer = MemorySegment("a","one",at+1000,at+1500,"No.")
        val isolated = answer.copy(id="other",sessionId="two")
        MemoryStore.save(context,question)
        JournalStore.commit(context,listOf(question),listOf(EntryDraft("发布时间",sources=setOf("q"))))
        MemoryStore.saveSegments(context,listOf(answer,isolated))
        assertTrue(JournalStore.pending(db,Long.MAX_VALUE,10).isEmpty())
        assertEquals(listOf("q","a"),MemoryStore.neighbors(db,question,Long.MAX_VALUE).map { it.id })
        assertEquals(listOf("a"),MemoryStore.replies(db,listOf(question),Long.MAX_VALUE).map { it.id })
        assertFalse(MemoryStore.saveSegments(context,listOf(question,answer)))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun repliesStayInsideTheSummaryBoundary() = runBlocking {
        val local = MemoryDay(day.toLocalDate(),java.time.ZoneId.systemDefault())
        val t = local.summaryTime.toInstant().toEpochMilli()
        val a = MemorySegment("a","session",t-1500,t-1100,"准备发布吗")
        val b = MemorySegment("b","session",t-900,t-800,"可以")
        val c = b.copy(id="c",startedAt=t,endedAt=t+300)
        MemoryStore.saveSegments(context,listOf(b,a,c))
        assertEquals(listOf("a"),JournalStore.pending(db,Long.MAX_VALUE,20).map { it.id })
        assertEquals(listOf("b"),MemoryStore.replies(db,listOf(a),Long.MAX_VALUE).map { it.id })
        JournalStore.commit(context,listOf(a),listOf(EntryDraft("已确认",sources=setOf("a"))))
        val d = MemorySegment("d","session",t+1500,t+1800,"稍后再讨论")
        MemoryStore.save(context,d)
        JournalStore.commit(context,listOf(d),listOf(EntryDraft("稍后讨论",sources=setOf("d"))))
        assertEquals(listOf("已确认"),JournalStore.blocks(db,local.start,t).map { it.title })
        assertEquals(listOf("稍后讨论"),JournalStore.blocks(db,t,local.end).map { it.title })
    }

    @Test fun versionFifteenKeepsRawRepliesAndOnlyRemovesTheirQueueEntries() = runBlocking {
        seed(1)
        MemoryStore.save(context,MemorySegment("yes","session",at+2000,at+2200,"好的"))
        db.execSQL("INSERT INTO journal_pending VALUES('yes',?)",arrayOf(at+2000))
        db.version=15
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals(2L,count("ambient_memory"))
        assertEquals("s1",JournalStore.pending(db,Long.MAX_VALUE,10).single().id)
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun linksWaitForTheirOldestPendingEntryAndRecheckBeforeSaving() = runBlocking {
        suspend fun add(i: Int) = JournalStore.saveBlock(context,null,at+i*1000L,EntryDraft("发布计划$i"),null)
        val last = add(3)
        val second = add(2)
        val stale = BlockLinks.next(db)!!
        assertEquals(listOf(second,last),stale.pending)
        val first = add(1)
        assertFalse(BlockLinks.commit(context,stale,emptySet()))
        JournalWork.defer(db,"link/$second",System.currentTimeMillis())
        val head = BlockLinks.next(db)!!
        assertEquals(listOf(first),head.pending)
        assertTrue(BlockLinks.commit(context,head,emptySet()))
        assertNull(BlockLinks.next(db))
        JournalWork.success(db,"link/$second")
        assertEquals(listOf(second,last),BlockLinks.next(db)!!.pending)
    }

    @Test fun upgradingDoesNotEnqueueOldNotes() = runBlocking {
        seed(1)
        assertFalse(organize(1))
        db.version=14
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertTrue(organize(0))
        assertEquals(1L,count("block"))
        assertEquals(1,calls)
    }
}
