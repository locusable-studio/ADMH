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
import com.locusable.admh.domain.usage.TokenUsageCategory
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

    private fun segments(body: JSONObject): JSONArray {
        val input = body.getJSONArray("input")
        val data = (0 until input.length()).map(input::getJSONObject).last { it.optString("role") == "user" }
        return JSONObject(data.getString("content")).getJSONArray("segments")
    }

    private fun topic(row: JSONObject, title: String) = JSONObject().put("title",title)
        .put("body",row.getString("text")).put("kind","note").put("pages",JSONArray())
        .put("people",JSONArray()).put("category_ids",JSONArray())
        .put("source_quote",row.getString("text").take(5))
        .put("sources",JSONArray().put(row.getString("id")))

    private fun result(events: JSONArray = JSONArray()) = JSONObject().put("events",events)
        .put("page_descriptions",JSONArray()).put("skipped_sources",JSONArray())

    private suspend fun organize(maxWorking: Int) = JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
        val rows = segments(body)
        sizes.add(rows.length())
        val args = result().put("review_grouping",false)
        if (rows.length() <= maxWorking) {
            val item = topic(rows.getJSONObject(0),"发布安排")
            for (i in 1 until rows.length()) item.getJSONArray("sources").put(rows.getJSONObject(i).getString("id"))
            args.getJSONArray("events").put(JSONObject().put("topics",JSONArray().put(item)))
        }
        response("organize_journal",args)
    }

    @Test fun fullCoverageCommitsOnceAndIdleIsFree() = runBlocking {
        seed(80)
        assertFalse(organize(80))
        assertTrue(organize(80))
        assertEquals(1,calls)
        assertEquals(80L,count("block_source"))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun reducedSizeSurvivesReopenAndEverySourceIsSaved() = runBlocking {
        seed(80)
        assertFalse(organize(1))
        RecordingDatabase.get(context).close()
        repeat(79) { assertFalse(organize(1)) }
        assertTrue(organize(1))
        assertEquals(92,calls)
        assertEquals(listOf(80,40,20,10,5,2), sizes.filter { it > 1 }.distinct())
        assertTrue(sizes.drop(17).all { it == 1 })
        assertEquals(0L,count("journal_pending"))
        assertEquals(0L,count("journal_batch_size"))
        assertEquals(80L,count("block_source"))
    }

    @Test fun repeatedEmptyResultsStopWithoutDroppingAnySources() = runBlocking {
        seed(80)
        assertFalse(organize(0))
        assertTrue(organize(0))
        RecordingDatabase.get(context).close()
        repeat(100) { assertTrue(organize(0)) }
        assertEquals(4,calls)
        assertEquals(80L,count("journal_pending"))
        assertEquals(0L,count("journal_skipped"))
        // Simulate time passing. Neither app restarts nor new work reset the cooldown.
        db.execSQL("UPDATE journal_backoff SET retry_at=0")
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        assertFalse(organize(1))
        assertEquals(79L,count("journal_pending"))
        while (!organize(80)) assertTrue(calls <= 10)
        assertTrue(calls <= 10)
        assertEquals(80L,count("block_source"))
    }

    @Test fun omittedSourcesCannotSilentlyDisappearOrAlsoBeSkipped() {
        val rows = listOf(MemorySegment("s1","a",at,at+900,"星河发布"),
            MemorySegment("s2","a",at+1000,at+1900,"回滚条件"))
        val drafts = listOf(EntryDraft("发布",sources=setOf("s1")))
        val args = result()
        assertThrows(IllegalArgumentException::class.java) { JournalAgent.coverage(args,rows,drafts) }
        args.getJSONArray("skipped_sources").put("s2")
        assertEquals(setOf("s2"),JournalAgent.coverage(args,rows,drafts))
        args.getJSONArray("skipped_sources").put("s1")
        assertThrows(IllegalArgumentException::class.java) { JournalAgent.coverage(args,rows,drafts) }
    }

    @Test fun evenRepeatedFailuresRemainEligibleForAutomaticRecovery() = runBlocking {
        seed(1)
        var now = at
        repeat(8) {
            JournalStore.deferSegment(context,"s1","limit",now)
            val next = db.compileStatement("SELECT retry_at FROM journal_retry").simpleQueryForLong()
            assertTrue(next in (now+1)..(now+86400000L))
            assertTrue(JournalStore.pending(db,Long.MAX_VALUE,1,next-1).isEmpty())
            assertEquals("s1",JournalStore.pending(db,Long.MAX_VALUE,1,next).single().id)
            assertTrue(JournalWork.ready(db,JournalWork.ORGANIZE,next))
            now = next
        }
    }

    private suspend fun notes(grouped: Boolean, review: JSONObject, count: Int = 2) {
        seed(count)
        if (count == 3) db.execSQL("UPDATE ambient_memory SET text='周末约了牙医洗牙' WHERE id='s3'")
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            if (body.getString("_usage_purpose") == "background:review_events") {
                assertEquals(1536,body.getInt("max_output_tokens"))
                response("review_events",review)
            } else {
                val rows = segments(body)
                val first = topic(rows.getJSONObject(0),"灰度范围")
                val second = topic(rows.getJSONObject(1),"回滚条件")
                val events = JSONArray()
                if (grouped) events.put(JSONObject().put("title","星河发布").put("body","已确认灰度和回滚")
                    .put("topics",JSONArray().put(first).put(second)))
                else for (item in listOf(first,second)) events.put(JSONObject().put("topics",JSONArray().put(item)))
                if (count == 3) events.put(JSONObject().put("topics",JSONArray().put(topic(rows.getJSONObject(2),"牙医预约"))))
                response("organize_journal",result(events))
            }
        })
    }

    @Test fun ellipsisDoesNotBreakModelGroupingOrTriggerAnotherReview() = runBlocking {
        notes(true,JSONObject())
        assertEquals(1,calls)
        assertEquals(2L,count("block WHERE parent_id IS NOT NULL"))
        assertEquals(1L,count("block WHERE title='星河发布' AND parent_id IS NULL"))
    }

    @Test fun shortConversationNeedsNoAdditionalRequest() = runBlocking {
        notes(false,JSONObject())
        assertEquals(1,calls)
        assertEquals(2L,count("block"))
    }

    @Test fun secondPassOnlyAddsAParentAndSummarySeesIt() = runBlocking {
        notes(false,JSONObject("""{"groups":[{"members":[0,1],"title":"星河发布","body":"灰度和回滚"}]}"""),count=3)
        assertEquals(2,calls)
        assertEquals(2L,count("block WHERE parent_id IS NOT NULL"))
        assertEquals(5L,count("block_source"))
        assertTrue(JournalAgent.finishDueDays(context,{},day.plusDays(1)) { _,rows ->
            assertEquals(setOf("星河发布","牙医预约"),rows.filter { it.parent == null }.map { it.title }.toSet())
            assertEquals(setOf("灰度范围","回滚条件"),rows.filter { it.parent != null }.map { it.title }.toSet())
            "已复核"
        })
        assertTrue(organize(0))
        assertEquals(2,calls)
        assertEquals(TokenUsageCategory.EVENT_REVIEW,TokenUsageCategory.fromPurpose("background:review_events"))
    }

    @Test fun invalidReviewDoesNotRetryOrDeleteDrafts() = runBlocking {
        notes(false,JSONObject("""{"groups":[{"members":[0,0],"title":"错误","body":"错误"}]}"""),count=3)
        assertEquals(2,calls)
        assertEquals(3L,count("block WHERE parent_id IS NULL"))
        assertEquals(3L,count("block_source"))
        assertEquals(0L,count("journal_pending"))
        assertFalse(JournalWork.ready(db,JournalWork.REVIEW))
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

    @Test fun mixedFailureRun() = runBlocking { alternating(true) }
    @Test fun mixedFailureFixedAnswer() = runBlocking { alternating(false) }
    private suspend fun alternating(changing: Boolean) {
        seed(80)
        repeat(80) { i ->
            val idle = JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,_ ->
                val args = result()
                args.getJSONArray("skipped_sources").put("S" + (if (changing) calls % 6 else 0))
                response("organize_journal",args)
            }
            assertEquals(i>0,idle)
        }
        assertEquals(4,calls)
        assertEquals(0L,count("block_source"))
        assertEquals(80L,count("journal_pending"))
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        repeat(5) { if (!organize(80)) assertTrue(calls<=10) }
        assertEquals(80L,count("block_source"))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun unexplainedBlanketSkipIsRejected() = runBlocking {
        seed(80)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val args = result()
            repeat(rows.length()) { args.getJSONArray("skipped_sources").put(rows.getJSONObject(it).getString("id")) }
            response("organize_journal",args)
        })
        println("skip calls=$calls skipped=${count("journal_skipped")} sources=${count("ambient_memory")} pending=${count("journal_pending")} blocks=${count("block")}")
        assertEquals(0L,count("journal_skipped"))
        assertEquals(80L,count("journal_pending"))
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

    @Test fun reviewThresholdAndRateLimit() = runBlocking {
        var serial = 0
        suspend fun run(n: Int, fail: Boolean=false, requested: Boolean?=null) {
            serial++
            val rows = List(n) { MemorySegment("id$serial-$it","run$serial",at+it*1000L,at+it*1000L+900,"讨论事情的后续安排") }
            MemoryStore.saveSegments(context,rows)
            JournalStore.commit(context,rows,rows.map { EntryDraft("事项${it.id}",sources=setOf(it.id)) },review=requested)
            DraftReview.run(context,Long.MAX_VALUE,config,{}) { _,_,_ ->
                if (fail) { calls++; throw AiHttpException(429,"limited") }
                response("review_events",JSONObject().put("groups",JSONArray()))
            }
        }
        for (n in listOf(2,3,12,13)) run(n)
        assertEquals(3,calls)
        run(5,requested=false)
        assertEquals(3,calls)
        run(2,requested=true)
        assertEquals(4,calls)
        run(3,true)
        assertFalse(JournalWork.ready(db,JournalWork.PROVIDER))
        seed(1)
        assertTrue(organize(1))
        assertEquals(5,calls)
        assertEquals(1L,count("journal_pending"))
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

    @Test fun measuredPromptSizes() = runBlocking {
        seed(3)
        var base=0L
        var review=0L
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val purpose = body.getString("_usage_purpose")
            val transport = JSONObject(body.toString()).apply { remove("_usage_purpose") }
            val tokens=ContextTokens.request(transport)
            if (purpose.endsWith("review_events")) {
                review=tokens
                response("review_events",JSONObject().put("groups",JSONArray()))
            } else {
                base=tokens
                val events=JSONArray()
                val rows=segments(body)
                repeat(3) { events.put(JSONObject().put("topics",JSONArray().put(topic(rows.getJSONObject(it),"事项$it")))) }
                response("organize_journal",result(events))
            }
        })
        println("threeNotes baseInput=$base reviewInput=$review requests=$calls")
        assertEquals(2,calls)
    }

    @Test fun costOfOneShortNote() = runBlocking { measureInput(1) }
    @Test fun costOfEightyShortSegments() = runBlocking { measureInput(80) }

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
            args.getJSONArray("events").put(JSONObject().put("topics",JSONArray().put(item)))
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
        db.execSQL("DROP TRIGGER clear_journal_pending_backoff")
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

    private fun change(vararg ids: Int): JSONObject = JSONObject().put("groups",JSONArray().put(
        JSONObject().put("members",JSONArray(ids.toList())).put("title","发布决定").put("body","改到周一发布")))

    private suspend fun review(reply: JSONObject = JSONObject().put("groups",JSONArray())) =
        DraftReview.run(context,Long.MAX_VALUE,config,{}) { _,_,_ -> response("review_events",reply) }

    @Test fun sameEvidenceIsReviewedOnceEvenWithNoChanges() = runBlocking {
        seed(1)
        val row = MemoryStore.read(db,"s1")!!
        JournalStore.commit(context,listOf(row),listOf(EntryDraft("原计划",sources=setOf(row.id))),review=true)
        assertTrue(review())
        RecordingDatabase.get(context).close()
        repeat(100) { assertFalse(review()) }
        assertEquals(1,calls)
        assertEquals(1L,count("journal_review WHERE evidence_revision=reviewed_revision AND needs_review=0"))
        val later = MemorySegment("second","session",at+5000,at+5500,"改到周一再发布")
        MemoryStore.save(context,later)
        val old = JournalStore.blocks(db).single()
        JournalStore.commit(context,listOf(later),listOf(EntryDraft("发布","改到周一再发布",
            mergeInto=old,sources=setOf(later.id))),review=true)
        assertTrue(review(change(0)))
        assertEquals("发布决定",JournalStore.blocks(db).single().title)
        assertEquals(listOf("s1","second"),JournalStore.sourceIds(db,old.id))
        assertEquals(1L,count("journal_review WHERE evidence_revision=2 AND reviewed_revision=2 AND needs_review=0"))
        assertFalse(review())
        assertEquals(2,calls)
    }

    @Test fun crossBatchReviewCombinesOnceAndPreservesEverySource() = runBlocking {
        seed(3)
        for (i in 1..3) {
            val item = MemoryStore.read(db,"s$i")!!
            JournalStore.commit(context,listOf(item),listOf(EntryDraft("话题$i",sources=setOf(item.id))))
            if (i < 3) assertFalse(review())
        }
        assertTrue(review(change(0,1)))
        assertEquals(2L,count("block WHERE parent_id IS NULL"))
        assertEquals(2L,count("block WHERE parent_id IS NOT NULL"))
        assertEquals(5L,count("block_source"))
        assertEquals(0L,count("journal_review WHERE needs_review=1 OR reviewed_revision<>evidence_revision"))
        RecordingDatabase.get(context).close()
        assertFalse(review())
        assertEquals(1,calls)
    }

    @Test fun providerOutageRetainsFirstPassAndResumesOnlyReview() = runBlocking {
        seed(1)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            if (body.getString("_usage_purpose")=="background:review_events") {
                assertEquals(1L,count("block"))
                assertEquals(0L,count("journal_pending"))
                calls++
                throw AiHttpException(429,"limited")
            }
            val item = topic(segments(body).getJSONObject(0),"原计划")
            response("organize_journal", result(JSONArray().put(JSONObject().put("topics",JSONArray().put(item))))
                .put("review_grouping",true))
        })
        RecordingDatabase.get(context).close()
        assertEquals(1L,count("journal_review WHERE needs_review=1"))
        assertFalse(review())
        db.execSQL("UPDATE journal_backoff SET retry_at=0")
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            assertEquals("background:review_events",body.getString("_usage_purpose"))
            response("review_events",change(0))
        })
        assertTrue(organize(1))
        assertEquals(3,calls)
        assertEquals("发布决定",JournalStore.blocks(db).single().title)
    }

    @Test fun editedNotesRejectLateModelOutput() = runBlocking {
        seed(1)
        val row = MemoryStore.read(db,"s1")!!
        JournalStore.commit(context,listOf(row),listOf(EntryDraft("初稿",sources=setOf("s1"))),review=true)
        val old = JournalStore.blocks(db).single()
        assertFalse(DraftReview.run(context,Long.MAX_VALUE,config,{}) { _,_,_ ->
            JournalStore.saveBlock(context,old,old.at,EntryDraft("用户修订"),null)
            response("review_events",change(0))
        })
        assertFalse(review())
        assertEquals("用户修订",JournalStore.blocks(db).single().title)
        assertEquals(1,calls)
    }

    @Test fun newEvidenceWhileReviewRunsSupersedesStaleOutput() = runBlocking {
        seed(1)
        val row = MemoryStore.read(db,"s1")!!
        JournalStore.commit(context,listOf(row),listOf(EntryDraft("初稿",sources=setOf("s1"))),review=true)
        val correction = MemorySegment("s2","session",at+2500,at+2800,"改到周一再发布")
        assertFalse(DraftReview.run(context,Long.MAX_VALUE,config,{}) { _,_,_ ->
            MemoryStore.save(context,correction)
            response("review_events",change(0))
        })
        val old = JournalStore.blocks(db).single()
        assertEquals("初稿",old.title)
        JournalStore.commit(context,listOf(correction),listOf(EntryDraft("日期","改到周一再发布",
            mergeInto=old,sources=setOf(correction.id))),review=true)
        assertTrue(review(change(0)))
        assertFalse(review())
        assertEquals(2,calls)
    }

    @Test fun shortReplyIsCitableAndVisibleInChatEvenIfItArrivesLate() = runBlocking {
        val question = MemorySegment("q","one",at,at+800,"Should we release tonight?")
        val answer = MemorySegment("a","one",at+1000,at+1500,"No.")
        val isolated = answer.copy(id="other",sessionId="two")
        MemoryStore.save(context,question)
        JournalStore.commit(context,listOf(question),listOf(EntryDraft("发布时间",sources=setOf("q"))))
        MemoryStore.saveSegments(context,listOf(answer,isolated))
        assertEquals(listOf("a"),JournalStore.pending(db,Long.MAX_VALUE,10).map { it.id })
        assertEquals(listOf("q","a"),MemoryStore.neighbors(db,question,Long.MAX_VALUE).map { it.id })
        val old = JournalStore.blocks(db).single()
        JournalStore.commit(context,listOf(answer),listOf(EntryDraft("发布时间","今晚不发布",sources=setOf("a"),mergeInto=old)))
        assertEquals(listOf("q","a"),JournalStore.sourceIds(db,old.id))
        assertFalse(MemoryStore.saveSegments(context,listOf(question,answer)))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun repliesAndReviewStayInsideTheSummaryBoundary() = runBlocking {
        val local = MemoryDay(day.toLocalDate(),java.time.ZoneId.systemDefault())
        val t = local.summaryTime.toInstant().toEpochMilli()
        val a = MemorySegment("a","session",t-1500,t-1100,"准备发布吗")
        val b = MemorySegment("b","session",t-900,t-800,"可以")
        val c = b.copy(id="c",startedAt=t,endedAt=t+300)
        MemoryStore.saveSegments(context,listOf(b,a,c))
        assertEquals(listOf("a","b"),JournalStore.pending(db,Long.MAX_VALUE,20).map { it.id })
        JournalStore.commit(context,listOf(a,b),listOf(EntryDraft("已确认",sources=setOf("a","b"))),review=true)
        val d = MemorySegment("d","session",t+1500,t+1800,"稍后再讨论")
        MemoryStore.save(context,d)
        JournalStore.commit(context,listOf(d),listOf(EntryDraft("稍后讨论",sources=setOf("d"))),review=true)
        assertEquals(listOf("已确认"),JournalReview.next(db,Long.MAX_VALUE).map { it.block.title })
        assertTrue(review())
        assertEquals(listOf("稍后讨论"),JournalReview.next(db,Long.MAX_VALUE).map { it.block.title })
    }

    @Test fun fallbackNeverCountsEarlierIntervalsOrResendsRejectedEvidence() = runBlocking {
        val t = MemoryDay(day.toLocalDate(),java.time.ZoneId.systemDefault()).summaryTime.toInstant().toEpochMilli()
        for (i in -2..2) {
            val row = MemorySegment("n$i","session",t+i*2000,t+i*2000+1000,"项目发布准备工作")
            MemoryStore.save(context,row)
            JournalStore.commit(context,listOf(row),listOf(EntryDraft("事项$i",sources=setOf(row.id))))
            if (i < 2) assertFalse(review())
        }
        assertEquals(listOf("事项0","事项1","事项2"),JournalReview.next(db,Long.MAX_VALUE).map { it.block.title })
        assertFalse(review(change(0,0)))
        db.execSQL("UPDATE journal_backoff SET retry_at=0")
        val next = MemorySegment("next","session",t+6000,t+6500,"后续计划需要调整")
        MemoryStore.save(context,next)
        JournalStore.commit(context,listOf(next),listOf(EntryDraft("新事项",sources=setOf(next.id))))
        assertFalse(review())
        assertEquals(1,calls)
    }

    @Test fun linksWaitForTheirOldestPendingEntryAndRecheckBeforeSaving() = runBlocking {
        suspend fun add(i: Int) = JournalStore.saveBlock(context,null,at+i*1000L,EntryDraft("发布计划$i"),null)
        val last = add(3)
        val second = add(2)
        val stale = BlockLinks.next(db)!!
        assertEquals(listOf(second,last),stale.pending)
        val first = add(1)
        assertFalse(BlockLinks.commit(context,stale,emptySet()))
        JournalWork.fail(db,"link/$second",System.currentTimeMillis())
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
        db.execSQL("DROP TABLE journal_review")
        db.version=14
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertFalse(review())
        assertEquals(0L,count("journal_review"))
        assertEquals(1L,count("block"))
        assertEquals(1,calls)
    }
}
