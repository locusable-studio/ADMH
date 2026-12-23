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
        for (i in 1..n) db.execSQL("""INSERT INTO ambient_memory(record_key,session_id,started_at,ended_at,text)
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

    private fun topic(row: JSONObject, title: String) = JSONObject().put("title",title).put("merge_into","").put("related",JSONArray())
        .put("body",row.getString("text")).put("kind","note").put("pages",JSONArray())
        .put("people",JSONArray()).put("category_ids",JSONArray())
        .put("sources",JSONArray().put(row.getString("id")))

    private fun event(vararg topics: JSONObject) = JSONObject().put("topics",JSONArray(topics.toList()))
    private fun result(vararg events: JSONObject) = JSONObject().put("events",JSONArray(events.toList()))
        .put("page_descriptions",JSONArray())

    private suspend fun organize(maxWorking: Int) = JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
        val rows = segments(body)
        sizes.add(rows.length())
        val args = result()
        if (rows.length() <= maxWorking) {
            val item = topic(rows.getJSONObject(0),"发布安排")
            for (i in 1 until rows.length()) item.getJSONArray("sources").put(rows.getJSONObject(i).getString("id"))
            args.getJSONArray("events").put(event(item))
        } else args.remove("events")
        response("organize_journal",args)
    }

    @Test fun categoryExtractionKeepsTheRuleInThePromptAndTheCurrentDescriptionInInput() = runBlocking {
        val prefixes = mutableSetOf<String>()
        val rules = listOf("正文只写跑步距离", "正文只写跑步用时")
        for ((i, rule) in rules.withIndex()) {
            val catalog = JournalCategories.list(db)
            JournalCategories.save(context, catalog, catalog.find { it.name == "跑步" }, "跑步", rule, "heart").apply(context)
            val start = at + i * 60_000L
            MemoryStore.save(context, MemorySegment("run$i", "track", start, start + 2000, "跑了五公里，用时半小时，周末去看展。"))
            assertFalse(JournalAgent.organize(context, Long.MAX_VALUE, config, {}) { _, _, request ->
                val instructions = request.getString("instructions")
                assertTrue(instructions.contains("按照匹配分类的 description 生成 title 和 body"))
                assertTrue(instructions.contains("不要添加无关内容"))
                assertFalse(instructions.contains(rule))
                prefixes.add(instructions + request.getJSONArray("tools"))
                val settings = JSONObject(request.getJSONArray("input").getJSONObject(0).getString("content"))
                val categories = settings.getJSONArray("categories")
                val running = List(categories.length(), categories::getJSONObject).single { it.getString("name") == "跑步" }
                assertEquals(rule, running.getString("description"))
                response("organize_journal", result())
            })
        }
        assertEquals(2, calls)
        assertEquals(1, prefixes.size)
    }

    @Test fun aShortMeetingCanPassSixtySegmentsWithoutSplitting() = runBlocking {
        seed(79)
        assertFalse(JournalWork.full(db))
        assertFalse(organize(79))
        assertTrue(organize(79))
        assertEquals(listOf(79),sizes)
        assertEquals(1,calls)
        assertEquals(79L,count("block_source"))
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
                    args.getJSONArray("events").put(event(item))
                }
                response("organize_journal",args)
            }
        }
        assertFalse(failed.getOrThrow())
        assertEquals(4,calls)
        assertEquals(2L,count("journal_pending"))
        assertEquals(1L,count("journal_retry"))
        assertEquals(0L,count("journal_skipped"))
        assertEquals(0L,count("journal_checkpoint"))
        db.execSQL("UPDATE journal_retry SET retry_at=0")
        repeat(2) { assertFalse(organize(2)) }
        assertEquals(2L,count("block_source"))
    }

    @Test fun replaySeesFiledEvidenceAndDoesNotMarkItSkipped() = runBlocking {
        seed(3)
        val rows = JournalStore.pending(db,Long.MAX_VALUE,3)
        val original = EntryDraft("回滚","错误率超过百分之一",sources=setOf("s2"))
        JournalStore.commit(context,rows,listOf(original))
        db.execSQL("DELETE FROM journal_skipped")
        db.execSQL("INSERT INTO journal_pending(memory_id,started_at) SELECT record_key,started_at FROM ambient_memory")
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

    @Test fun aMissingEventOverviewIsCorrectedByTheModelBeforeSaving() = runBlocking {
        val first = MemorySegment("a","one",at,at+300,"展厅开放时间改成十点")
        val next = MemorySegment("b","one",at+500,at+800,"首班接驳车提前十分钟到")
        MemoryStore.saveSegments(context,listOf(first,next))
        val overview = "展厅十点开放，首班接驳车会在开门前十分钟到达。"
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val event = event(topic(rows.getJSONObject(0),"开门时间"),topic(rows.getJSONObject(1),"车辆"))
                .put("title","展厅开放安排")
            if (calls == 1) {
                assertTrue(body.toString().contains("overview"))
                assertEquals(0L,count("block"))
                event.put("overview",overview)
            }
            response("organize_journal",result(event))
        })
        assertEquals(2,calls)
        val root = JournalStore.blocks(db,rootsOnly=true).single()
        assertEquals(overview,root.body)
        assertEquals(2,JournalStore.blocks(db,parent=root.id).size)
        assertEquals(listOf("a","b"),JournalStore.sourceIds(db,root.id))
    }

    @Test fun aNewAspectCanContinueAnUngroupedNoteWithoutAnExtraParent() = runBlocking {
        seed(3)
        assertFalse(JournalAgent.organize(context,at+1999,config,{}) { _,_,body ->
            val item = topic(segments(body).getJSONObject(0),"星河发布")
            response("organize_journal",result(event(item)))
        })
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val input = body.getJSONArray("input")
            val prior = (0 until input.length()).map { JSONObject(input.getJSONObject(it).getString("content")) }
                .single { it.has("existing_blocks") }.getJSONArray("existing_blocks").getJSONObject(0)
            val item = topic(segments(body).getJSONObject(0),"回滚条件")
            response("organize_journal",result(event(item).put("continue_root",prior.getString("id")).put("overview","星河发布已确定回滚条件")))
        })
        val blocks = JournalStore.blocks(db)
        assertEquals(2,calls)
        assertEquals(3,blocks.size)
        val root = blocks.single { it.parent == null }
        assertEquals("星河发布",root.title)
        assertEquals(setOf("星河发布","回滚条件"),blocks.filter { it.parent == root.id }.map { it.title }.toSet())
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,blocks.single { it.parent != null && it.title == "星河发布" }.id))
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
            response("organize_journal",result(event(item)))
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
        if (count == 3) db.execSQL("UPDATE ambient_memory SET text='周末约了牙医洗牙' WHERE record_key='s3'")
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val first = topic(rows.getJSONObject(0),"灰度范围")
            val second = topic(rows.getJSONObject(1),"回滚条件")
            val events = if (grouped) mutableListOf(event(first,second).put("title","星河发布").put("overview","已确认灰度和回滚"))
                else mutableListOf(event(first),event(second))
            if (count == 3) events.add(event(topic(rows.getJSONObject(2),"牙医预约")))
            response("organize_journal",result(*events.toTypedArray()))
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
        db.execSQL("UPDATE ambient_memory SET text='周五开放一成' WHERE record_key='s2'")
        db.execSQL("UPDATE ambient_memory SET session_id='other',started_at=started_at+360000,ended_at=ended_at+360000 WHERE record_key='s3'")
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            assertEquals(3,rows.length())
            val release = topic(rows.getJSONObject(0),"星河发布").put("body","周五开放一成")
            release.getJSONArray("sources").put(rows.getJSONObject(1).getString("id"))
            val other = topic(rows.getJSONObject(2),"星河发布")
            response("organize_journal",result(event(release),event(other)))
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
        fun entry(title: String, body: String) = JSONObject().put("title",title).put("body",body).put("merge_into","").put("related",JSONArray())
            .put("kind","note").put("pages",JSONArray()).put("people",JSONArray()).put("sources",JSONArray().put(next.id))
        val update = entry(root.title,"周五上线").put("merge_into",root.id)
        val topic = entry("问卷","月底截止")
        JournalAgent.organize(context,3000,config,{}) { _,_,request ->
            val batch = payload(request)
            val existing = batch.getJSONArray("existing_blocks")
            assertEquals(1,existing.length())
            val id = existing.getJSONObject(0).getString("id")
            assertEquals(JournalId.BLOCK.codes(db,listOf(root.id)).getValue(root.id),id)
            val source = batch.getJSONArray("segments").getJSONObject(0).getString("id")
            update.put("merge_into",id).put("sources",JSONArray().put(source))
            topic.put("sources",JSONArray().put(source))
            response("organize_journal",result(event(update,topic).put("continue_root",id).put("overview","周五上线，问卷月底截止。")))
        }
        val blocks = JournalStore.blocks(db,recordedOnly=true)
        assertEquals(3,blocks.size)
        assertEquals(root.id,blocks.single { it.parent == null }.id)
        assertEquals("讨论上线\n周五上线",blocks.single { it.parent == root.id && it.title == root.title }.body)
        assertTrue(blocks.single { it.parent == null }.body.contains("月底截止"))
        assertEquals(root.id,blocks.single { it.title == "问卷" }.parent)
        assertEquals(listOf(first.id,next.id),JournalStore.sourceIds(db,root.id))
        assertTrue(JournalStore.pending(db,3000,10).isEmpty())
        fun invalid(item: JSONObject) = runCatching {
            JournalAgent.parse(result(item),listOf(next),emptyList(),mapOf(root.id to root))
        }.isFailure
        assertTrue(invalid(event(entry("补充","内容").put("merge_into","unknown"))))
        assertTrue(invalid(event(entry("问卷","月底截止").put("merge_into",root.id)).put("continue_root","other")))
        assertTrue(invalid(event().put("title","空事件")))
        assertEquals(1,calls)
    }

    @Test fun tenMinutesOfSilenceSplitsTheQueueAndExpiresUnfinishedSpeech() = runBlocking {
        val first = MemorySegment("before","one",at,at+3000,"展会开幕的时间暂时安排在")
        val next = MemorySegment("after","one",at+603000,at+604000,"周末去参观美术馆")
        MemoryStore.saveSegments(context,listOf(first,next))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            assertEquals(1,rows.length())
            response("organize_journal",result().put("carry",JSONArray().put(rows.getJSONObject(0).getString("id"))))
        })
        assertEquals(1L,count("journal_pending"))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            assertEquals(0,payload(body).getJSONArray("carried").length())
            response("organize_journal",result(event(topic(segments(body).getJSONObject(0),"看展"))))
        })
        assertEquals(listOf(next.id),JournalStore.sourceIds(db,JournalStore.blocks(db).single().id))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun anExpiredMeetingIsReadOnlyEvenWhenTheModelTriesToContinueIt() = runBlocking {
        val first = MemorySegment("first","one",at,at+2000,"展会场地周五开放")
        MemoryStore.save(context,first)
        JournalStore.commit(context,listOf(first),listOf(EntryDraft("展会场地",sources=setOf(first.id))))
        val root = JournalStore.blocks(db).single()
        val next = MemorySegment("next","one",at+602000,at+605000,"展会场地已经订好")
        MemoryStore.save(context,next)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val history = payload(body).getJSONArray("existing_blocks").getJSONObject(0)
            assertTrue(history.getBoolean("read_only"))
            val id = history.getString("id")
            val item = topic(segments(body).getJSONObject(0),"场地预订")
            val proposed = if (calls == 0) event(item).put("continue_root",id).put("overview","周五开放的场地已经订好。")
                else event(item.put("related",JSONArray().put(id)))
            response("organize_journal",result(proposed))
        })
        assertEquals(2,calls)
        val saved = JournalStore.blocks(db,rootsOnly=true)
        assertEquals(2,saved.size)
        assertEquals(root,saved.single { it.id == root.id })
        assertEquals(setOf(root.id),JournalStore.related(db,saved.single { it.id != root.id }.id,false).keys)
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun unrelatedSpeechCannotBridgeAGapInsideOneSubmission() = runBlocking {
        val first = MemorySegment("first","one",at,at+2000,"展会场地周五开放")
        val other = MemorySegment("other","one",at+301000,at+302000,"周末徒步去山顶")
        val next = MemorySegment("next","one",at+602000,at+605000,"展会嘉宾已收到邀请")
        MemoryStore.saveSegments(context,listOf(first,other,next))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val a = topic(rows.getJSONObject(0),"展会场地")
            val b = topic(rows.getJSONObject(2),"嘉宾邀请")
            val walk = event(topic(rows.getJSONObject(1),"徒步"))
            val proposed = if (calls == 0) result(event(b,a).put("title","展会筹备").put("overview","周五开放场地，邀请已发出。"),walk)
                else result(event(a),walk,event(b))
            response("organize_journal",proposed)
        })
        assertEquals(2,calls)
        assertEquals(3,JournalStore.blocks(db,rootsOnly=true).size)
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun anUnrelatedBatchHeadCannotKeepAnOldSubtopicWritable() = runBlocking {
        val first = MemorySegment("first","one",at,at+2000,"展会周五开放，嘉宾周四报到")
        MemoryStore.save(context,first)
        val original = listOf(EntryDraft("展会",sources=setOf(first.id)),
            EntryDraft("报到时间",parentIndex=0,sources=setOf(first.id)))
        JournalStore.commit(context,listOf(first),original,batch=EventBatch())
        val family = JournalStore.blocks(db)
        val child = family.single { it.parent != null }
        val other = MemorySegment("other","one",at+301000,at+302000,"周末徒步去山顶")
        val next = MemorySegment("next","one",at+602000,at+605000,"嘉宾改为周三报到")
        MemoryStore.saveSegments(context,listOf(other,next))
        val invalid = EntryDraft("报到时间",next.text,mergeInto=child,sources=setOf(next.id))
        val rejected = runCatching {
            JournalStore.commit(context,listOf(other,next),listOf(invalid),batch=EventBatch())
        }.exceptionOrNull()
        assertTrue(rejected is IllegalArgumentException && "10 分钟" in rejected.message.orEmpty())
        assertEquals(2L,count("journal_pending"))
        assertEquals(family,JournalStore.blocks(db))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val prior = payload(body).getJSONArray("existing_blocks")
            val old = List(prior.length(),prior::getJSONObject).single { !it.isNull("parent_id") }
            assertFalse(old.getBoolean("read_only"))
            val item = topic(segments(body).getJSONObject(1),"报到改期")
            if (calls == 0) item.put("merge_into",old.getString("id")).put("replace",true)
            else item.put("related",JSONArray().put(old.getString("id")))
            response("organize_journal",result(event(item).put("overview","嘉宾周三报到。")))
        })
        assertEquals(2,calls)
        assertEquals(child,JournalStore.blocks(db,id=child.id).single())
        assertEquals(2,JournalStore.blocks(db,rootsOnly=true).size)
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun aMeetingCanContinueUntilTenMinutesAfterItsLatestSpeechEnds() = runBlocking {
        val first = MemorySegment("first","one",at,at+14000,"讨论展厅布置和交通安排")
        val overlap = MemorySegment("overlap","one",at+1000,at+2000,"展厅布置已完成")
        MemoryStore.saveSegments(context,listOf(first,overlap))
        JournalStore.commit(context,listOf(first,overlap),listOf(
            EntryDraft("展厅布置",sources=setOf(first.id,overlap.id))),batch=EventBatch())
        val root = JournalStore.blocks(db).single()
        MemoryStore.save(context,MemorySegment("next","two",at+613999,at+616000,"接着说接驳车，订了两辆"))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val prior = payload(body).getJSONArray("existing_blocks").getJSONObject(0)
            assertFalse(prior.getBoolean("read_only"))
            val item = topic(segments(body).getJSONObject(0),"接驳车辆")
            response("organize_journal",result(event(item).put("continue_root",prior.getString("id")).put("overview","展厅已布置完毕，接驳车订了两辆。")))
        })
        assertEquals(1,calls)
        assertEquals(root.id,JournalStore.blocks(db,rootsOnly=true).single().id)
        assertEquals(2,JournalStore.blocks(db,parent=root.id).size)
        assertEquals(listOf("first","overlap","next"),JournalStore.sourceIds(db,root.id))
    }

    @Test fun rotatingReportsKeepOneMeetingAcrossAFullBatchAndPreserveEachSource() = runBlocking {
        val reports = listOf("展厅布置","接驳车辆","餐点安排","嘉宾邀请")
        val rows = List(275) { i ->
            val text = when (i) {
                0 -> "展会筹备会开始，先说展厅布置"
                128 -> "展厅入口的指引牌也布置好了"
                255 -> "下一位汇报接驳车辆，已定两辆巴士"
                256 -> "我这边接着说餐点安排"
                274 -> "最后看嘉宾邀请，周四发出请柬"
                else -> "第${i}项准备工作已经完成"
            }
            MemorySegment("r$i","exhibit",at+i*3500L,at+i*3500L+2900,text)
        }
        MemoryStore.saveSegments(context,rows)
        val prefixes = mutableSetOf<String>()
        val inputs = mutableListOf<List<String>>()
        repeat(2) { pass ->
            assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,request ->
                val instructions = request.getString("instructions")
                assertTrue(instructions.contains("一场连续会议只建一个根事件"))
                prefixes.add(instructions + request.getJSONArray("tools"))
                val input = request.getJSONArray("input")
                inputs.add(List(input.length()) { input.getJSONObject(it).getString("content") })
                val batch = payload(request)
                val current = batch.getJSONArray("segments")
                assertEquals(if (pass == 0) 256 else 19,current.length())
                val opening = topic(current.getJSONObject(0),reports[pass*2])
                if (pass == 0) opening.getJSONArray("sources").put(current.getJSONObject(128).getString("id"))
                val meeting = event(opening,
                    topic(current.getJSONObject(current.length()-1),reports[pass*2+1]))
                    .put("title","展会筹备会")
                    .put("overview",if (pass == 0) "指引牌已布置，接驳巴士订了两辆。"
                        else "展厅和两辆接驳巴士已安排好，请柬周四发出。")
                if (pass == 0) {
                    assertFalse(batch.has("recent_root_ids"))
                } else {
                    val prior = batch.getJSONArray("existing_blocks")
                    val root = List(prior.length(),prior::getJSONObject).single { it.isNull("parent_id") }
                    assertEquals(setOf(root.getString("id")),batch.getJSONArray("recent_root_ids").journalIds())
                    meeting.put("continue_root",root.getString("id"))
                }
                response("organize_journal",result(meeting))
            })
        }
        assertEquals(2,calls)
        assertEquals(1,prefixes.size)
        assertEquals(inputs.first().dropLast(1), inputs.last().dropLast(1))
        assertNotEquals(inputs.first().last(), inputs.last().last())
        val blocks = JournalStore.blocks(db)
        val root = blocks.single { it.parent == null }
        assertEquals("展会筹备会",root.title)
        val topics = blocks.filter { it.parent == root.id }.sortedBy { it.at }
        assertEquals(reports,topics.map { it.title })
        assertEquals(listOf(listOf("r0","r128"),listOf("r255"),listOf("r256"),listOf("r274")),
            topics.map { JournalStore.sourceIds(db,it.id) })
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun aRecentMeetingCanReceiveAnUpdateWithoutAbsorbingTheNextDiscussion() = runBlocking {
        val first = MemorySegment("first","session",at,at+1000,"展会场地冲突，需要改期")
        MemoryStore.save(context,first)
        JournalStore.commit(context,listOf(first),listOf(EntryDraft("展会改期",first.text,sources=setOf(first.id))))
        val prior = JournalStore.blocks(db).single()
        MemoryStore.saveSegments(context,listOf(
            MemorySegment("date","session",at+2000,at+3000,"那就改到周五，今天的会到这里"),
            MemorySegment("staff","session",at+4000,at+5000,"单独聊一下展会招人，周末面试两名志愿者"),
        ))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,request ->
            val rules = request.getString("instructions")
            assertTrue(rules.contains("归属不清时分开记录"))
            assertTrue(rules.contains("同一问题的背景、问答、方案、决定和下一步合写"))
            val batch = payload(request)
            val id = batch.getJSONArray("recent_root_ids").getString(0)
            val rows = batch.getJSONArray("segments")
            val update = topic(rows.getJSONObject(0),prior.title).put("merge_into",id)
            val staffing = topic(rows.getJSONObject(1),"展会志愿者面试")
            response("organize_journal",result(event(update).put("continue_root",id),event(staffing)))
        })
        val blocks = JournalStore.blocks(db,ascending=true)
        assertEquals(listOf(prior.title,"展会志愿者面试"),blocks.map { it.title })
        assertTrue(blocks.all { it.parent == null })
        assertEquals(listOf("first","date"),JournalStore.sourceIds(db,prior.id))
        assertEquals(listOf("staff"),JournalStore.sourceIds(db,blocks.last().id))
        assertEquals(1,calls)
    }

    @Test fun adjacentHistoryExcludesUnrelatedSessionsQuietGapsAndManualEdits() = runBlocking {
        val previous = listOf(
            MemorySegment("old","one",at,at+1000,"上午讨论订票"),
            MemorySegment("other","two",at+55000,at+56000,"另一次录音里的读书会"),
            MemorySegment("edited","one",at+57000,at+58000,"校对说明书"),
        )
        MemoryStore.saveSegments(context,previous)
        JournalStore.commit(context,previous,previous.map { EntryDraft(it.text,sources=setOf(it.id)) })
        val edited = JournalStore.blocks(db).single { it.title == "校对说明书" }
        JournalStore.applyChange(context,JournalChange(edited,"用户修订的说明书"))
        MemoryStore.save(context,MemorySegment("next","one",at+60000,at+61000,"展会筹备会开始"))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,request ->
            val batch = payload(request)
            assertEquals(3,batch.getJSONArray("existing_blocks").length())
            assertFalse(batch.has("recent_root_ids"))
            response("organize_journal",result(event(topic(segments(request).getJSONObject(0),"展会筹备会"))))
        })
        assertEquals(4,JournalStore.blocks(db,rootsOnly=true).size)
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
                val group = event(item)
                val prior = payload(body).getJSONArray("existing_blocks")
                assertEquals(listOf(0,1,3)[i],prior.length())
                if (i > 0) {
                    val history = (0 until prior.length()).map(prior::getJSONObject)
                    val root = history.single { it.isNull("parent_id") }
                    assertEquals(labels.first(),root.getString("title"))
                    group.put("overview",if (i == 1) "星河新版周五先开放一成，错误率超百分之一就回滚。"
                        else "星河新版周五先开放一成，改成超过百分之二才回滚。")
                    if (i == 1) group.put("continue_root",root.getString("id"))
                    else {
                        val child = history.single { it.getString("title") == labels[i] }
                        assertEquals(root.getString("id"),child.getString("parent_id"))
                        item.put("merge_into",child.getString("id")).put("replace",true)
                    }
                }
                response("organize_journal",result(group))
            })
        }
        val blocks = JournalStore.blocks(db)
        val parent = blocks.single { it.parent==null }
        assertEquals(2,blocks.count { it.parent==parent.id })
        assertTrue(words.first() in parent.body && words.last() in parent.body)
        assertFalse(words[1] in parent.body)
        assertEquals(listOf("s0","s1","s2"),JournalStore.sourceIds(db,parent.id))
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
            db.execSQL("UPDATE block SET revision=revision+1 WHERE record_key=?",arrayOf(id))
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
            assertFalse(payload(body).has("context_replies"))
            for (row in rows.drop(1)) assertFalse(body.toString().contains(row.text))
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
        db.execSQL("CREATE TABLE journal_review(root_id TEXT PRIMARY KEY REFERENCES block(record_key) ON DELETE CASCADE)")
        db.execSQL("INSERT INTO journal_review VALUES(?)",arrayOf(original.id))
        db.execSQL("INSERT INTO journal_backoff(job,failures,retry_at) VALUES('review',2,9999999999999),('provider',2,9999999999999)")
        db.execSQL("INSERT INTO journal_retry(memory_id,retry_at,reason) VALUES('s2',9999999999999,'limit')")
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
            args.getJSONArray("events").put(event(item))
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
        db.execSQL("UPDATE ambient_memory SET ended_at=? WHERE record_key='s1'",arrayOf(at+20000))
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
                response("organize_journal",result(event(note)))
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
        db.execSQL("INSERT INTO journal_summary(day_start,day_end,content) VALUES(?,?,?)",arrayOf<Any>(local.start,local.end,"保留"))
        suspend fun insert(id: String, time: Long) {
            val row = MemorySegment(id,"room",time,time+100,"明天上午去参加发布会")
            MemoryStore.save(context,row)
            JournalStore.commit(context,listOf(row),listOf(EntryDraft("发布会",sources=setOf(id))))
            assertEquals("保留",db.compileStatement("SELECT content FROM journal_summary").simpleQueryForString())
            assertEquals(0L,count("journal_dirty"))
        }
        insert("after",boundary)
        db.execSQL("INSERT INTO journal_snapshot(day_start) VALUES(?)",arrayOf(local.start))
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

    @Test fun lowInformationAndDuplicatesDoNotRestartTheExtractionTimer() = runBlocking {
        val question = MemorySegment("q","one",at,at+800,"Should we release tonight?")
        val answer = MemorySegment("a","one",at+1000,at+1500,"No.")
        val isolated = answer.copy(id="other",sessionId="two")
        MemoryStore.save(context,question)
        JournalStore.commit(context,listOf(question),listOf(EntryDraft("发布时间",sources=setOf("q"))))
        val arrivals = MemoryStore.journalArrivals.value
        MemoryStore.saveSegments(context,listOf(question,answer,isolated))
        assertEquals(arrivals,MemoryStore.journalArrivals.value)
        assertTrue(JournalStore.pending(db,Long.MAX_VALUE,10).isEmpty())
        assertEquals(listOf("q"),MemoryStore.neighbors(db,question,Long.MAX_VALUE).map { it.id })
        assertNotNull(MemoryStore.read(db,"a"))
        assertNull(MemoryStore.readForAi(db,"a"))
        assertFalse(MemoryStore.saveSegments(context,listOf(question,answer)))
        assertEquals(0L,count("journal_pending"))
        MemoryStore.save(context,question.copy(id="change",text="改成两成"))
        assertEquals(arrivals+1,MemoryStore.journalArrivals.value)
    }

    @Test fun replayFiltersLowInformationEvenWhenManuallyQueuedAndPromoted() = runBlocking {
        val rows = listOf("嗯。","先开放一成","好的。","改成两成","本地标记为低信息的句子").mapIndexed { i,text ->
            MemorySegment("s$i","room",at+i*1000,at+i*1000+500,text,lowInfo=i==4)
        }
        MemoryStore.saveSegments(context,rows)
        db.execSQL("UPDATE ambient_memory SET low_info=0 WHERE record_key='s2'")
        db.execSQL("INSERT OR IGNORE INTO journal_pending(memory_id,started_at) SELECT record_key,started_at FROM ambient_memory")
        assertFalse(organize(0))
        assertEquals(0,calls)
        assertEquals(4L,count("journal_pending"))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val input = segments(body)
            assertEquals(2,input.length())
            assertEquals("先开放一成",input.getJSONObject(0).getString("text"))
            assertEquals("改成两成",input.getJSONObject(1).getString("text"))
            for (i in listOf(0,2,4)) assertFalse(payload(body).toString().contains(rows[i].text))
            response("organize_journal",result(event(topic(input.getJSONObject(1),"调整范围"))))
        })
        assertEquals(0L,count("journal_pending"))
        assertEquals(1,calls)
        assertEquals(5L,count("ambient_memory"))
        assertEquals(listOf("s3"),JournalStore.sourceIds(db,JournalStore.blocks(db).single().id))
        val tools = processingTools(context,ConversationTime(day.plusHours(1))) {}
        val search = tools.getValue("search_sources")
        assertFalse(search.schema.toString().contains("include_low_info"))
        val found = search.execute(JSONObject().put("include_low_info",true))
        assertEquals(2,found.getJSONArray("sources").length())
        val contextRows = tools.getValue("read_source_context").execute(JSONObject().put("id","s1"))
        assertEquals(2,contextRows.getJSONArray("sources").length())
        for (i in listOf(0,2,4)) for (tool in listOf("read_source","read_source_context")) {
            val args = JSONObject().put("id",rows[i].id)
            assertTrue(runCatching { tools.getValue(tool).execute(args) }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun unfinishedAudioAndExpiredRetriesKeepAnOrderedWakeUpWithoutNewSpeech() = runBlocking {
        assertNull(JournalWork.headWakeDelay(db,at,at,at))
        seed(2)
        val started = at + 5000
        assertNull(JournalWork.headWakeDelay(db,at,at,started))
        assertEquals(JournalWork.RETRY_MILLIS,JournalWork.headWakeDelay(db,started,at,started))
        assertTrue(JournalStore.pending(db,at,60).isEmpty())
        JournalStore.deferSegment(context,"s1","invalid",started)
        val due = started + JournalWork.RETRY_MILLIS
        assertEquals(1L,JournalWork.headWakeDelay(db,started,started,due-1))
        assertTrue(JournalStore.pending(db,started,60,due-1).isEmpty())
        assertEquals(0L,JournalWork.headWakeDelay(db,started,started,due))
        assertEquals("s1",JournalStore.pending(db,started,60,due).single().id)
    }

    @Test fun lowInformationStaysLocalAcrossTheSummaryBoundary() = runBlocking {
        val local = MemoryDay(day.toLocalDate(),java.time.ZoneId.systemDefault())
        val t = local.summaryTime.toInstant().toEpochMilli()
        val a = MemorySegment("a","session",t-1500,t-1100,"准备发布吗")
        val b = MemorySegment("b","session",t-900,t-800,"可以")
        val c = b.copy(id="c",startedAt=t,endedAt=t+300)
        MemoryStore.saveSegments(context,listOf(b,a,c))
        assertEquals(listOf("a"),JournalStore.pending(db,Long.MAX_VALUE,20).map { it.id })
        assertEquals(listOf("a"),MemoryStore.neighbors(db,a,Long.MAX_VALUE).map { it.id })
        JournalStore.commit(context,listOf(a),listOf(EntryDraft("已确认",sources=setOf("a"))))
        val d = MemorySegment("d","session",t+1500,t+1800,"稍后再讨论")
        MemoryStore.save(context,d)
        JournalStore.commit(context,listOf(d),listOf(EntryDraft("稍后讨论",sources=setOf("d"))))
        assertEquals(listOf("已确认"),JournalStore.blocks(db,local.start,t).map { it.title })
        assertEquals(listOf("稍后讨论"),JournalStore.blocks(db,t,local.end).map { it.title })
    }

    @Test fun eventChangesPromoteTheOriginalAspectAndKeepItsEvidence() = runBlocking {
        suspend fun add(i: Int, text: String, configure: (JSONObject,JSONObject,JSONArray) -> Unit) {
            MemoryStore.save(context,MemorySegment("e$i","session",at+i*1000,at+i*1000+500,text))
            assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
                assertEquals(1,body.getJSONArray("tools").length())
                val change = topic(segments(body).getJSONObject(0),"名额")
                val group = event(change)
                configure(group,change,payload(body).getJSONArray("existing_blocks"))
                response("organize_journal",result(group))
            })
        }
        add(1,"开放一成") { group,_,_ -> group.put("title","展馆试开放") }
        val root = JournalStore.blocks(db).single()
        assertEquals("展馆试开放",root.title)
        add(2,"改成两成") { _,d,b ->
            assertEquals("名额",b.getJSONObject(0).getString("aspect"))
            d.put("merge_into",b.getJSONObject(0).getString("id")).put("replace",true)
        }
        assertEquals("改成两成",JournalStore.blocks(db).single().body)
        add(3,"超过半小时暂停放号") { group,d,b ->
            d.put("title","排队处理")
            group.put("continue_root",b.getJSONObject(0).getString("id"))
                .put("overview","试开放两成并限制排队")
        }
        val all = JournalStore.blocks(db)
        assertEquals(3,all.size)
        assertEquals(root.id,all.single { it.parent==null }.id)
        assertEquals("试开放两成并限制排队",all.single { it.id==root.id }.body)
        assertEquals(listOf("e1","e2","e3"),JournalStore.sourceIds(db,root.id))
        val first = all.single { it.title=="名额" }
        assertEquals(root.id,first.parent)
        assertEquals("改成两成",first.body)
        assertEquals(listOf("e1","e2"),JournalStore.sourceIds(db,first.id))
        assertEquals(listOf("开放一成","改成两成"),JournalEvents.history(db,first.id).map { it.second })
        assertEquals(listOf("e3"),JournalStore.sourceIds(db,all.single { it.title=="排队处理" }.id))
        assertEquals(0L,count("block_link_pending"))
        assertEquals(0L,count("journal_pending"))
        assertEquals(3,calls)
        assertEquals(0,db.rawQuery("PRAGMA foreign_key_check",null).use { it.count })
    }

    @Test fun updatingAnAspectIncludesEverySiblingAndRefreshesTheParentInOneRequest() = runBlocking {
        seed(28)
        val initial = JournalStore.pending(db,Long.MAX_VALUE,60)
        val rootDraft = EntryDraft("展馆试开放","原先只开放一成",sources=setOf("s1"))
        val topics = initial.mapIndexed { index,row ->
            EntryDraft("独立方面$index","开头要保留" + "说明".repeat(180) + "结尾$index",
                parentIndex=0,sources=setOf(row.id),change=EventChange(aspect="独立方面$index"))
        }
        JournalStore.commit(context,initial,listOf(rootDraft)+topics,batch=EventBatch())
        val first = JournalStore.blocks(db).single { it.parent == null }
        val next = MemorySegment("follow","session",at+40000,at+40100,"展馆试开放范围改成两成")
        MemoryStore.save(context,next)
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val prior = payload(body).getJSONArray("existing_blocks")
            val group = List(prior.length(),prior::getJSONObject)
            val parent = group.single { it.isNull("parent_id") }
            val children = group.filter { it.optString("parent_id")==parent.getString("id") }
            assertEquals(28,children.size)
            assertEquals(topics.map { it.title to it.body }.toSet(),
                children.map { it.getString("title") to it.getString("body") }.toSet())
            val changed = children.single { !it.getBoolean("read_only") }
            assertEquals("独立方面27",changed.getString("title"))
            val update = topic(segments(body).getJSONObject(0),"独立方面27")
                .put("merge_into",changed.getString("id")).put("replace",true)
            response("organize_journal",result(event(update).put("title","展馆试开放安排")
                .put("overview","开放两成名额，其他安排继续执行")))
        })
        assertEquals(1,calls)
        val parent = JournalStore.blocks(db,id=first.id).single()
        assertEquals("展馆试开放安排",parent.title)
        assertEquals("开放两成名额，其他安排继续执行",parent.body)
        assertEquals(28,JournalStore.blocks(db,parent=parent.id).size)
        assertEquals(0L,count("block_link_pending"))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun staleFamilyCannotClobberAnEditedSiblingOrAcknowledgeTheHead() = runBlocking {
        seed(2)
        JournalStore.commit(context,JournalStore.pending(db,Long.MAX_VALUE,60),
            listOf(EntryDraft("展馆开放","开放一成",sources=setOf("s1","s2")),
                EntryDraft("排队","半小时",sources=setOf("s1"),parentIndex=0),
                EntryDraft("范围","一成",sources=setOf("s2"),parentIndex=0)),batch=EventBatch())
        val old = JournalStore.blocks(db)
        val parent = old.single { it.parent == null }
        val target = old.single { it.title=="范围" }
        val sibling = old.single { it.title=="排队" }
        val next = MemorySegment("next","session",at+5000,at+5500,"开放范围扩大到两成")
        MemoryStore.save(context,next)
        val snapshot = listOf(parent) + JournalStore.blocks(db,descendantOf=parent.id)
        JournalStore.saveBlock(context,sibling,sibling.at,EntryDraft("手动标题","十分钟"),parent.id)
        val update = EntryDraft("范围","两成",sources=setOf(next.id),mergeInto=target,
            change=EventChange(replace=true,overview="过时的结果"))
        val stale = runCatching {
            JournalStore.commit(context,listOf(next),listOf(update),
                batch=EventBatch(families=mapOf(parent.id to snapshot)))
        }.exceptionOrNull()
        assertTrue(stale is IllegalStateException)
        assertEquals("十分钟",JournalStore.blocks(db,id=sibling.id).single().body)
        assertEquals(1L,count("journal_pending"))
        val updated = JournalStore.blocks(db,id=parent.id).single()
        assertTrue(updated.body.isEmpty())
        assertEquals(sibling.id,JournalStore.blocks(db,parent=parent.id).single { it.title=="手动标题" }.id)
        val latest = listOf(updated)+JournalStore.blocks(db,descendantOf=parent.id)
        JournalStore.commit(context,listOf(next),listOf(update.copy(change=EventChange(replace=true,
            overview="手动标题调整为十分钟，开放范围扩大到两成。"))),
            batch=EventBatch(families=mapOf(parent.id to latest)))
        val summary = JournalStore.blocks(db,id=parent.id).single().body
        assertTrue(summary.contains("两成"))
        assertTrue(summary.contains("手动标题"))
        assertTrue(summary.contains("十分钟"))
        assertFalse(summary.contains("一成"))
    }

    @Test fun editsAreReadOnlyAndUndoRestoresAspectHistory() = runBlocking {
        seed(1)
        assertFalse(organize(1))
        val initial = JournalStore.blocks(db).single()
        val number = JournalId.BLOCK.codes(db,listOf(initial.id)).getValue(initial.id)
        val before = JournalEvents.history(db,initial.id)
        assertEquals(1,before.size)
        JournalStore.applyChange(context,JournalChange(initial,"手动修订"))
        assertFalse(JournalEvents.state(db,JournalStore.blocks(db).single())!!.editable)
        JournalHistory.undo(JournalHistory.list(db,0).first(),"撤销").apply(context)
        assertEquals(before,JournalEvents.history(db,initial.id))
        assertTrue(JournalEvents.state(db,JournalStore.blocks(db).single())!!.editable)
        JournalStore.applyChange(context,JournalChange(initial,null))
        assertEquals(0L,count("journal_fact"))
        val unrelated = JournalStore.saveBlock(context,null,at+4000,EntryDraft("其他安排"),null)
        assertNotEquals(number,JournalId.BLOCK.codes(db,listOf(unrelated)).getValue(unrelated))
        JournalHistory.undo(JournalHistory.list(db,0).first(),"撤销").apply(context)
        assertEquals(number,JournalId.BLOCK.codes(db,listOf(initial.id)).getValue(initial.id))
        assertEquals(before,JournalEvents.history(db,initial.id))
        assertEquals(1L,count("journal_aspect"))
    }

    @Test fun factHistoryFormatsBothLanguagesAtLargeFont() {
        for (locale in listOf(java.util.Locale.US,java.util.Locale.CHINA)) {
            val conf = android.content.res.Configuration(app.resources.configuration)
            conf.setLocale(locale)
            conf.fontScale = 1.6f
            conf.screenWidthDp = 320
            val localized = app.createConfigurationContext(conf)
            val label = localized.getString(R.string.j_fact_history)
            assertFalse(label.contains("%"))
            assertTrue(label.contains(if (locale==java.util.Locale.US) "View changes" else "查看变更记录"))
            val paint = android.text.TextPaint().apply { textSize=16f*conf.fontScale }
            val layout = android.text.StaticLayout.Builder.obtain(label,0,label.length,paint,240).build()
            assertEquals(label.length,layout.getLineEnd(layout.lineCount-1))
        }
    }

    @Test fun aSeparateDiscussionBreaksAnEventEvenWithinSecondsInOneBatch() = runBlocking {
        val texts = listOf("开放一成","改成两成","周五检修咖啡机","超过半小时暂停放号")
        MemoryStore.saveSegments(context,texts.mapIndexed { i,text ->
            MemorySegment("e$i","session",at+i*1000,at+i*1000+500,text)
        })
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val a = topic(rows.getJSONObject(1),"名额")
            val old = rows.getJSONObject(0).getString("id")
            a.getJSONArray("sources").put(old)
            a.put("previous",JSONArray().put(JSONObject().put("source",old).put("quote","开放一成")))
            val b = topic(rows.getJSONObject(2),"周五检修咖啡机")
            val c = topic(rows.getJSONObject(3),"排队处理")
            val proposed = if (calls == 0) result(event(a,c).put("title","展馆试开放").put("overview","名额两成，排队半小时暂停。"),event(b))
                else result(event(a),event(b),event(c.put("related",JSONArray().put("T1"))))
            response("organize_journal",proposed)
        })
        val all = JournalStore.blocks(db)
        assertEquals(2,calls)
        assertEquals(listOf("名额","周五检修咖啡机","排队处理"),all.sortedBy { it.at }.map { it.title })
        assertTrue(all.all { it.parent == null })
        val quota = all.single { it.title == "名额" }
        assertEquals(setOf(quota.id),JournalStore.related(db,all.single { it.title=="排队处理" }.id,false).keys)
        assertEquals("改成两成",quota.body)
        assertEquals(listOf("开放一成","改成两成"),JournalEvents.history(db,quota.id).map { it.second })
        assertEquals(4L,db.compileStatement("SELECT count(DISTINCT memory_id) FROM block_source").simpleQueryForLong())
        assertEquals(0L,count("block_link_pending"))
    }

    @Test fun returningToAnEarlierAgendaItemDoesNotCombineItsSeparateTurns() = runBlocking {
        val texts = listOf("先确认展厅入口在东边","接下来安排接驳车","再说入口，东门需要放指引牌")
        MemoryStore.saveSegments(context,texts.mapIndexed { i,text ->
            MemorySegment("r$i","meeting",at+i*2000,at+i*2000+500,text)
        })
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val rows = segments(body)
            val a = topic(rows.getJSONObject(0),"展厅入口")
            val b = topic(rows.getJSONObject(1),"接驳车")
            val c = topic(rows.getJSONObject(2),"入口指引")
            val meeting = if (calls == 0) {
                a.getJSONArray("sources").put(rows.getJSONObject(2).getString("id"))
                event(a,b)
            } else event(a,b,c)
            response("organize_journal",result(meeting.put("title","展会筹备会").put("overview","东门将放置指引牌，接驳车另行安排。")))
        })
        assertEquals(2,calls)
        val root = JournalStore.blocks(db,rootsOnly=true).single()
        val children = JournalStore.blocks(db,parent=root.id,ascending=true)
        assertEquals(listOf("展厅入口","接驳车","入口指引"),children.map { it.title })
        assertEquals(listOf("r0","r1","r2"),children.map { JournalStore.sourceIds(db,it.id).single() })
    }

    @Test fun earlierEventAndItsUnfinishedSpeechCannotResumeAcrossAnotherSavedEvent() = runBlocking {
        val rows = listOf("展馆周五开放","展馆的开放比例改成","咖啡机周六检修","展馆入口在东门").mapIndexed { i,text ->
            MemorySegment("p$i","one",at+i*2000,at+i*2000+500,text)
        }
        MemoryStore.saveSegments(context,rows)
        JournalStore.commit(context,rows.take(2),listOf(EntryDraft("展馆开放",sources=setOf("p0"))),
            batch=EventBatch(hold=setOf("p1")))
        val original = JournalStore.blocks(db).single()
        JournalStore.commit(context,listOf(rows[2]),listOf(EntryDraft("咖啡机检修",sources=setOf("p2"))),batch=EventBatch())
        val latest = JournalStore.blocks(db,ascending=true).last()
        val failed = runCatching {
            JournalStore.commit(context,listOf(rows[3]),listOf(EntryDraft("入口",existingRoot=original,sources=setOf("p3"))),
                batch=EventBatch(families=mapOf(original.id to listOf(original))))
        }.exceptionOrNull()
        assertTrue(failed is IllegalStateException)
        assertEquals(1L,count("journal_pending"))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val batch = payload(body)
            assertEquals(0,batch.getJSONArray("carried").length())
            val prior = batch.getJSONArray("existing_blocks")
            val history = List(prior.length(),prior::getJSONObject)
            val old = history.single { it.getString("title")==original.title }
            val current = history.single { it.getString("title")==latest.title }
            assertTrue(old.getBoolean("read_only"))
            assertFalse(current.getBoolean("read_only"))
            assertEquals(setOf(current.getString("id")),batch.getJSONArray("recent_root_ids").journalIds())
            val item = topic(segments(body).getJSONObject(0),"入口")
            val id = old.getString("id")
            val proposed = if (calls == 0) event(item).put("continue_root",id).put("overview","展馆入口在东门。")
                else event(item.put("related",JSONArray().put(id)))
            response("organize_journal",result(proposed))
        })
        assertEquals(2,calls)
        val saved = JournalStore.blocks(db,rootsOnly=true,ascending=true)
        assertEquals(listOf("展馆开放","咖啡机检修","入口"),saved.map { it.title })
        assertEquals(setOf(original.id),JournalStore.related(db,saved.last().id,false).keys)
    }

    @Test fun newDiscussionAtTheHeadOfTheBatchClosesThePreviouslyActiveEvent() = runBlocking {
        val rows = listOf("开放范围定为一成","周末徒步去山顶","展馆开放扩大到两成").mapIndexed { i,text ->
            MemorySegment("s$i","one",at+i*2000,at+i*2000+500,text)
        }
        MemoryStore.saveSegments(context,rows)
        JournalStore.commit(context,rows.take(1),listOf(EntryDraft("展馆开放",sources=setOf("s0"))),batch=EventBatch())
        val original = JournalStore.blocks(db).single()
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val prior = payload(body).getJSONArray("existing_blocks").getJSONObject(0)
            assertFalse(prior.getBoolean("read_only"))
            val next = segments(body)
            val b = topic(next.getJSONObject(0),"周末徒步")
            val c = topic(next.getJSONObject(1),"扩大开放")
            if (calls == 0) c.put("merge_into",prior.getString("id"))
            response("organize_journal",result(event(c),event(b)))
        })
        assertEquals(2,calls)
        assertEquals(3,JournalStore.blocks(db,rootsOnly=true).size)
        assertEquals(original,JournalStore.blocks(db,id=original.id).single())
    }

    @Test fun skippedDiscussionBetweenBatchesIsVisibleOrPreventsResumingWhenTruncated() = runBlocking {
        val speech = listOf("展馆定在周五开放","换个话题，聊一下周末徒步","先从北门出发","沿着湖边走",
            "到山顶集合","下午坐车回来","展馆入口设在东侧")
        val rows = speech.mapIndexed { i,text -> MemorySegment("p$i","session",at+i*30000,at+i*30000+500,text) }
        MemoryStore.saveSegments(context,rows)
        JournalStore.commit(context,rows.dropLast(1),listOf(EntryDraft("展馆开放",sources=setOf("p0"))),batch=EventBatch())
        var attempts = 0
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val batch = payload(body)
            val previous = batch.getJSONArray("preceding_context")
            val history = batch.getJSONArray("existing_blocks").getJSONObject(0)
            if (attempts++ == 0) {
                assertEquals(speech.subList(1,6),List(previous.length()) { previous.getJSONObject(it).getString("text") })
                assertFalse(history.getBoolean("read_only"))
                throw RequestContextLimitException()
            }
            assertEquals(1,previous.length())
            assertTrue(history.getBoolean("read_only"))
            val item = topic(segments(body).getJSONObject(0),"展馆入口")
            response("organize_journal",result(event(item)))
        })
        assertEquals(2,attempts)
        assertEquals(2,JournalStore.blocks(db,rootsOnly=true).size)
        assertEquals(5L,count("journal_skipped"))
    }

    @Test fun onlyTheFinalEventAndTopicMayContinueInTheNextFragment() {
        val row = MemorySegment("s","session",at,at+500,"讨论场地、接驳车和返程")
        val input = JSONObject().put("id",row.id).put("text",row.text)
        val prior = listOf(EntryDraft("场地",change=EventChange(group=1)),
            EntryDraft("接驳车",change=EventChange(group=2)),EntryDraft("返程",change=EventChange(group=2)))
        fun parse(group: Int, index: Int): List<EntryDraft> {
            val item = topic(input,"补充安排").put("resume_topic",index)
            val args = result(event(item).put("resume_event",group).put("overview","接驳车和返程均在讨论中。"))
            return JournalSubmission.parse(args,listOf(row),emptyList(),earlier=prior)
        }
        assertTrue(runCatching { parse(1,1) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { parse(2,2) }.exceptionOrNull() is IllegalArgumentException)
        val combined = JournalFragments.combine(prior,parse(2,3))
        assertEquals(3,combined.size)
        assertEquals(row.text,combined.last().body)
    }

    @Test fun carryCanOnlyBecomeEvidenceWithFreshSpeechAndNeverRunsAlone() = runBlocking {
        val unfinished = "虚构展馆开放安排".repeat(70) + "展馆的开放比例改成"
        MemoryStore.save(context,MemorySegment("part","one",at,at+500,unfinished))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val id = segments(body).getJSONObject(0).getString("id")
            response("organize_journal",result().put("carry",JSONArray().put(id)))
        })
        assertEquals(1L,count("journal_carry"))
        assertTrue(organize(0))
        MemoryStore.save(context,MemorySegment("filler","one",at+800,at+900,"好的。"))
        MemoryStore.save(context,MemorySegment("next","one",at+1000,at+1500,"两成了"))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val evidence = payload(body).getJSONArray("carried").getJSONObject(0)
            assertEquals(unfinished,evidence.getString("text"))
            val item = topic(segments(body).getJSONObject(0),"展馆开放")
            item.getJSONArray("sources").put(evidence.getString("id"))
            response("organize_journal",result(event(item)))
        })
        assertEquals(listOf("part","next"),JournalStore.sourceIds(db,JournalStore.blocks(db).single().id))
        assertEquals(0L,count("journal_carry"))
        assertEquals(0L,count("journal_skipped"))
        assertEquals(2,calls)
    }

    @Test fun expansionKeepsLegacyEvidenceAndDoesNotRestoreAnExcludedCategory() = runBlocking {
        seed(1)
        JournalStore.commit(context,JournalStore.pending(db,Long.MAX_VALUE,1),
            listOf(EntryDraft("试开放","先开放一成",sources=setOf("s1"))))
        val parent = JournalStore.blocks(db).single()
        db.execSQL("INSERT INTO block_category(block_id,category_id,origin) VALUES(?,'items','excluded')",arrayOf(parent.id))
        val second = MemorySegment("later","session",at+3000,at+3200,"排队一小时暂停")
        MemoryStore.save(context,second)
        JournalStore.commit(context,listOf(second),listOf(EntryDraft("排队","一小时暂停",
            existingRoot=parent,sources=setOf(second.id),change=EventChange(aspect="排队",overview="先试开放并限制排队"))),
            batch=EventBatch(families=mapOf(parent.id to listOf(parent))))
        val family = JournalStore.blocks(db,id=parent.id) + JournalStore.blocks(db,descendantOf=parent.id)
        val first = family.single { it.body=="先开放一成" }
        assertEquals(parent.id,first.parent)
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,first.id))
        val same = MemorySegment("same","session",at+4000,at+4200,"先开放一成")
        MemoryStore.save(context,same)
        val interrupted = runCatching {
            JournalStore.commit(context,listOf(same),listOf(EntryDraft(first.title,first.body,
                mergeInto=first,sources=setOf(same.id),categories=setOf("items"))),
                batch=EventBatch(families=mapOf(parent.id to family)))
        }.exceptionOrNull()
        assertTrue(interrupted is IllegalStateException)
        assertEquals(1L,count("journal_pending"))
        assertEquals(listOf("先开放一成"),JournalEvents.history(db,first.id).map { it.second })
        assertEquals("excluded",JournalCategories.links(db,listOf(first.id)).getValue(first.id)["items"])
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,first.id))
    }

    @Test fun existingLegacyChildrenDontEraseTheOriginalFactOnNextChange() = runBlocking {
        seed(2)
        JournalStore.commit(context,JournalStore.pending(db,Long.MAX_VALUE,2),listOf(
            EntryDraft("试开放","仅限内部账号",sources=setOf("s1")),
            EntryDraft("名额","开放一成",sources=setOf("s2"),parentIndex=0)))
        val parent = JournalStore.blocks(db,rootsOnly=true).single()
        fun family() = JournalStore.blocks(db,id=parent.id) + JournalStore.blocks(db,descendantOf=parent.id)
        val later = MemorySegment("later","session",at+4000,at+4200,"排队一小时暂停")
        MemoryStore.save(context,later)
        JournalStore.commit(context,listOf(later),listOf(EntryDraft("排队","一小时暂停",
            existingRoot=parent,sources=setOf(later.id),change=EventChange(overview="仅限内部账号，开放一成，排队一小时暂停。"))),
            batch=EventBatch(families=mapOf(parent.id to family())))
        val saved = family().drop(1).single { it.body == "仅限内部账号" }
        assertEquals(listOf("s1"),JournalStore.sourceIds(db,saved.id))
        assertEquals(listOf("仅限内部账号"),JournalEvents.history(db,saved.id).map { it.second })
        assertTrue("仅限内部账号" in family().first().body)
        val update = MemorySegment("next","session",at+5000,at+5200,"还有设备限制")
        MemoryStore.save(context,update)
        JournalStore.commit(context,listOf(update),listOf(EntryDraft("设备","设备限制",
            existingRoot=family().first(),sources=setOf(update.id),change=EventChange(overview="内部账号与设备受限，名额一成，排队一小时暂停。"))),
            batch=EventBatch(families=mapOf(parent.id to family())))
        assertEquals(4,family().drop(1).size)
        assertEquals(saved.id,family().single { it.body=="仅限内部账号" }.id)
    }

    @Test fun singleChildCorrectionAndLateAspectNeverRevertTheParent() = runBlocking {
        seed(1)
        JournalStore.commit(context,JournalStore.pending(db,Long.MAX_VALUE,1),listOf(
            EntryDraft("试开放","开放一成",sources=setOf("s1")),
            EntryDraft("名额","一成",parentIndex=0,sources=setOf("s1"))),batch=EventBatch())
        val rootId = JournalStore.blocks(db,rootsOnly=true).single().id
        fun family() = JournalStore.blocks(db,id=rootId) + JournalStore.blocks(db,descendantOf=rootId)
        val newest = MemorySegment("newest","session",at+5000,at+5500,"名额改成两成")
        MemoryStore.save(context,newest)
        JournalStore.commit(context,listOf(newest),listOf(EntryDraft("范围","两成",
            mergeInto=family().last(),sources=setOf(newest.id),change=EventChange(replace=true,overview="试开放改为两成。"))),
            batch=EventBatch(families=mapOf(rootId to family())))
        assertTrue("两成" in family().first().body && "一成" !in family().first().body)
        val late = MemorySegment("late","session",at+3000,at+3200,"排队不能超过一小时")
        MemoryStore.save(context,late)
        JournalStore.commit(context,listOf(late),listOf(EntryDraft("排队","一小时",existingRoot=family().first(),
            sources=setOf(late.id),change=EventChange(overview="一成，一小时",eventTitle="一成试点"))),
            batch=EventBatch(families=mapOf(rootId to family())))
        val parent = family().first()
        assertEquals("试开放",parent.title)
        assertTrue(parent.body.isEmpty())
        assertEquals(setOf("两成","一小时"),family().drop(1).map { it.body }.toSet())
        assertEquals(listOf("s1","late","newest"), JournalStore.sourceIds(db,rootId))
    }

    @Test fun numbersAreStableAcrossTasksButOnlyReturnedIdsAreUsable() = runBlocking {
        MemoryStore.save(context,MemorySegment("first","session",at,at+900,"展馆改到周六开放"))
        val original = JournalStore.pending(db,Long.MAX_VALUE,1).single()
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val segment = segments(body).getJSONObject(0)
            assertEquals("S1",segment.getString("id"))
            assertEquals("A1",segment.getString("session"))
            val row = topic(segment,"改到周六开放").put("body","")
            response("organize_journal",result(event(row).put("title","展馆安排")))
        })
        val block = JournalStore.blocks(db).single()
        assertEquals("改到周六开放",block.body)
        RecordingDatabase.get(context).close()
        val tools = ChatSources().tools(context,journalSearchTools(context,ConversationTime(day.plusDays(1)),
            mutableMapOf(),mutableMapOf(),progress={}) + processingTools(context,ConversationTime(day.plusDays(1))) {})
        val read = tools.getValue("read_source")
        fun source(code: String) = JSONObject().put("id",code)
        assertTrue(runCatching { read.execute(source("S1")) }.isFailure)
        val result = tools.getValue("search_journal").execute(JSONObject())
            .getJSONArray("blocks").getJSONObject(0)
        assertEquals("B1",result.getString("id"))
        assertEquals("S1",result.getJSONArray("source_ids").getString(0))
        assertTrue(runCatching { read.execute(source("B1")) }.isFailure)
        assertTrue(runCatching { read.execute(source("S2")) }.isFailure)
        val raw = read.execute(source("S1"))
        assertEquals(original.text,raw.getString("text"))
        assertEquals("A1",raw.getString("session_id"))
        assertFalse(raw.has("started_at"))
    }

    @Test fun samePassageCanSupplyBothEarlierAndCurrentValues() = runBlocking {
        val text = "试开放原计划一成，后来决定提高到三成"
        MemoryStore.save(context,MemorySegment("s1","session",at,at+500,text))
        assertFalse(JournalAgent.organize(context,Long.MAX_VALUE,config,{}) { _,_,body ->
            val segment = segments(body).getJSONObject(0)
            val old = JSONObject().put("source",segment.getString("id")).put("quote","原计划一成")
            val entry = topic(segment,"范围").put("body","试开放三成").put("previous",JSONArray().put(old))
            response("organize_journal",result(event(entry)))
        })
        val block = JournalStore.blocks(db).single()
        assertEquals("试开放三成",block.body)
        assertEquals(listOf("原计划一成","试开放三成"),JournalEvents.history(db,block.id).map { it.second })
        assertEquals(listOf(block),JournalStore.blocks(db,query="一成"))
        assertEquals(1,calls)
    }

    @Test fun versionSeventeenUpgradeLeavesTheQueueAndManualEditsIntact() = runBlocking {
        seed(255)
        assertFalse(JournalWork.full(db))
        val original = JournalStore.saveBlock(context,null,at,EntryDraft("手记","保留我的正文"),null)
        for (name in listOf("journal_context_limit","journal_audio_wait","journal_fact","journal_aspect","journal_carry")) db.execSQL("DROP TABLE $name")
        db.version=17
        RecordingDatabase.get(context).close()
        assertEquals(RecordingDatabase.VERSION,db.version)
        assertEquals("保留我的正文",JournalStore.blocks(db,id=original).single().body)
        assertEquals(255L,count("journal_pending"))
        assertEquals(0L,count("journal_fact"))
        MemoryStore.save(context,MemorySegment("s256","one",at+256000,at+257000,"讨论试开放范围"))
        assertTrue(JournalWork.full(db))
        JournalWork.waitForAudio(db,at)
        assertTrue(JournalWork.waitingForAudio(db))
        assertFalse(organize(256))
        assertEquals(listOf(256),sizes)
        assertFalse(JournalWork.waitingForAudio(db))
        assertEquals(0L,count("journal_pending"))
    }

    @Test fun versionFifteenKeepsRawRepliesAndOnlyRemovesTheirQueueEntries() = runBlocking {
        seed(1)
        MemoryStore.save(context,MemorySegment("yes","session",at+2000,at+2200,"好的"))
        db.execSQL("INSERT INTO journal_pending(memory_id,started_at) VALUES('yes',?)",arrayOf(at+2000))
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
