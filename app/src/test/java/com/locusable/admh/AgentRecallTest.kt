package com.locusable.admh

import android.app.Application
import android.content.ContextWrapper
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskReceipts
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.*
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.settings.JournalPermissions
import com.locusable.admh.data.settings.memoryDisplayPreferences
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolCall
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.ui.memory.JournalChatModel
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
class AgentRecallTest {
    private val app = RuntimeEnvironment.getApplication()
    private val root = File(app.filesDir, UUID.randomUUID().toString())
    private val context = object : ContextWrapper(app) { override fun getFilesDir() = root }
    private val db get() = RecordingDatabase.get(context).writableDatabase
    private val now = ZonedDateTime.of(2026,11,20,16,0,0,0,ZoneOffset.UTC)
    private val at = now.minusHours(1).toInstant().toEpochMilli()
    private var serial = 0

    @Before fun setup() {
        AppLanguage.initialize(app)
        memoryDisplayPreferences(context).edit().putBoolean("semantic-search",false).commit()
    }

    @After fun close() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    private fun calls(vararg calls: Pair<String,JSONObject>): String {
        val output = JSONArray(calls.map { (name,args) ->
            JSONObject().put("type","function_call").put("name",name)
                .put("call_id","call-${++serial}").put("arguments",args.toString())
        })
        return JSONObject().put("status","completed").put("output",output).toString()
    }

    private fun answer(text: String, vararg links: String) = calls("answer_journal" to
        JSONObject().put("answer",text).put("links",JSONArray(links.toList())))

    private fun JSONObject.output(back: Int = 1): JSONObject {
        val input = getJSONArray("input")
        return JSONObject(input.getJSONObject(input.length()-back).getString("output"))
    }

    @Test fun correctionReopensTheActualRecordWithoutTrustingOldClaimsOrMissingLinks() = runBlocking {
        val id = JournalStore.put(db,null,at,EntryDraft("港湾评审","最终改为周五。"),null)
        JournalStore.put(db,null,at+1,EntryDraft("港湾评审","另一个项目，周日。"),null)
        JournalStore.message(context,true,"港湾评审哪天？")
        JournalStore.message(context,false,"周四。",listOf("removed",id))
        val question = "再核对刚才那条，后来改到哪天了？"
        JournalStore.message(context,true,question)
        val turn = JournalTurn(question)
        val code = JournalId.BLOCK.codes(db,listOf(id)).getValue(id)
        var step = 0
        val reply = JournalAgent.ask(context,question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            when (step++) {
                0 -> {
                    val input = body.getJSONArray("input")
                    assertEquals(listOf("user","assistant","user"),List(input.length()) { input.getJSONObject(it).getString("role") })
                    val past = JSONObject(input.getJSONObject(1).getString("content")).getJSONObject("history")
                    assertTrue(past.getBoolean("links_incomplete"))
                    assertEquals(listOf(code),past.getJSONArray("linked_entries").let { List(it.length(),it::getString) })
                    assertEquals(question,JSONObject(input.getJSONObject(2).getString("content")).getString("question"))
                    assertFalse(input.toString().contains(id))
                    assertThrows(IllegalArgumentException::class.java) {
                        turn.sources.restore(JSONObject().put("block_id",code),"update_journal")
                    }
                    answer("周四。",code)
                }
                1 -> {
                    assertTrue(body.output().has("error"))
                    calls("read_journal" to JSONObject().put("id",code))
                }
                else -> {
                    assertEquals("最终改为周五。",body.output().getString("body"))
                    answer("周五。",code)
                }
            }
        })
        assertEquals(3,step)
        assertEquals(listOf(id),reply.links)
        assertNull(reply.confirmation)
    }

    @Test fun phraseMissOpensOnlyTheMatchingFallbackAndKeepsDateAndTodoFilters() = runBlocking {
        val target = JournalStore.put(db,null,at,EntryDraft("星港","周五安排评审",kind="todo"),null)
        JournalStore.put(db,null,at+1,EntryDraft("星港 评审","另一项日记"),null)
        val finished = EntryDraft("星港 评审","已办",kind="todo")
        val completed = JournalStore.put(db,null,at+2,finished,null)
        JournalStore.put(db,JournalStore.blocks(db,id=completed).single(),at+2,finished,null,done=true)
        JournalStore.put(db,null,at-86_400_000,EntryDraft("星港 评审","昨天的",kind="todo"),null)
        JournalStore.put(db,null,at+3,EntryDraft("星星","港口在修建",kind="todo"),null)
        val turn = JournalTurn("今天星港评审还有什么待办？").also { it.now = now }
        var step = 0
        val reply = JournalAgent.ask(context,turn.question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            when (step++) {
                0 -> calls("resolve_search_date_range" to JSONObject().put("date","2026-11-20"))
                1 -> calls("search_journal" to JSONObject().put("query","星港 评审").put("done",false).put("kind","todo"))
                2 -> {
                    val miss = body.output()
                    assertEquals(0,miss.getInt("total"))
                    val retry = miss.getJSONObject("retry")
                    val args = retry.getJSONObject("arguments")
                    assertFalse(args.getBoolean("done"))
                    assertEquals("todo",args.getString("kind"))
                    val tools = body.getJSONArray("tools")
                    val active = List(tools.length()) { tools.getJSONObject(it).getString("name") }
                    assertTrue("semantic_journal" in active)
                    assertFalse("semantic_sources" in active)
                    calls(retry.getString("tool") to args)
                }
                else -> {
                    val batch = body.output()
                    assertTrue(batch.getBoolean("candidates_only"))
                    assertFalse(batch.has("total"))
                    val blocks = batch.getJSONArray("blocks")
                    assertEquals(1,blocks.length())
                    assertEquals("周五安排评审",blocks.getJSONObject(0).getString("body"))
                    answer("安排周五评审。",blocks.getJSONObject(0).getString("id"))
                }
            }
        })
        assertEquals(listOf(target),reply.links)
    }

    @Test fun transcriptSearchShowsLateMatchAndRespectsSpeakerDateAndQuestionCutoff() = runBlocking {
        val text = "讨论测试流程。".repeat(120) + "星港的评审确定在周五。"
        MemoryStore.saveSegments(context,listOf(
            MemorySegment("a","session",at,at+1000,text),
            MemorySegment("b","session",at-86_400_000,at-86_399_000,"星港的评审暂定周三。"),
            MemorySegment("c","session",at+1000,at+4_000_000,"星港的评审改成周六。"),
        ))
        val time = ConversationTime(now)
        time.selectRange(JSONObject().put("date","2026-11-20"))
        val tools = processingTools(context,time) {}
        val args = JSONObject().put("query"," 星港 ")
        val results = tools.getValue("search_sources").execute(args).getJSONArray("sources")
        assertEquals(1,results.length())
        val preview = results.getJSONObject(0)
        assertTrue(preview.getBoolean("truncated"))
        assertTrue(preview.getInt("offset") > 0)
        assertTrue(preview.getString("text").contains("周五"))
        val fuzzy = tools.getValue("semantic_sources")
        assertEquals(1,fuzzy.execute(args).getJSONArray("matches").length())
        assertEquals(0,fuzzy.execute(args.put("self_only",true)).getJSONArray("matches").length())
        val read = tools.getValue("read_source")
        assertTrue(read.execute(JSONObject().put("id","b")).getBoolean("outside_query_range"))
        assertTrue(runCatching { read.execute(JSONObject().put("id","c")) }.isFailure)
    }

    @Test fun recallDoesNotRankOneCommonCharacterOrAFragmentOfAnEnglishWordAsEvidence() {
        val query = ContentIndex.RecallQuery(listOf("AI星港 评审"))
        assertEquals(0,query.score("paid for coffee。星星与港口。"))
        assertTrue(query.score("星港的评审") > query.score("星港"))
        assertTrue(query.score("AI研发") > 0)
        assertTrue(ContentIndex.RecallQuery(listOf("猫")).score("橘猫") > 0)
        val exact = query.score("讨论 AI星港 评审。")
        assertEquals(listOf("exact","both"),JournalVectors.rankMatches(
            listOf("both" to 2,"exact" to exact),listOf("both" to 0.8)))
    }

    @Test fun independentReadsKeepOrderAndErrorsWithoutRunningMixedBatchesOrHiddenTools() = runBlocking {
        val ran = mutableListOf<String>()
        val tools = listOf("read","hidden","write").associateWith { name ->
            ToolDefinition(JsonSchema.obj("query" to JsonSchema.string()),name) { args ->
                ran.add(name + args.getString("query"))
                JSONObject().put("value",args.getString("query"))
            }
        }
        val result = StructuredResultTool("finish","回答","",JsonSchema.obj()) { Unit }
        fun read(q: String) = "read" to JSONObject().put("query",q)
        var step = 0
        runTaskAgent(AiConfig(model="gpt-6.3-astra"),JSONArray(),result,
            tools=tools,availableTools={ listOf("read","write") },batchReads=setOf("read","hidden"),request={ _,_,body ->
                when (step++) {
                    0 -> {
                        assertTrue(body.getBoolean("parallel_tool_calls"))
                        calls(read("a"),"write" to read("b").second)
                    }
                    1 -> {
                        assertTrue(ran.isEmpty())
                        assertTrue(body.output(2).has("error") && body.output().has("error"))
                        calls(read("a"),"hidden" to read("b").second)
                    }
                    2 -> {
                        assertTrue(ran.isEmpty())
                        calls(read("a"),"read" to JSONObject(),read("b"),read("a"),read("c"))
                    }
                    else -> {
                        assertEquals(listOf("reada","readb"),ran)
                        val input = body.getJSONArray("input")
                        for (i in 1..5) assertEquals(input.getJSONObject(input.length()-i-5).getString("call_id"),
                            input.getJSONObject(input.length()-i).getString("call_id"))
                        assertEquals("a",body.output(5).getString("value"))
                        assertEquals("arguments.query",body.output(4).getString("field"))
                        assertEquals("b",body.output(3).getString("value"))
                        assertEquals("already_loaded",body.output(2).getString("status"))
                        assertTrue(body.output(1).has("error"))
                        calls("finish" to JSONObject())
                    }
                }
            })
        assertEquals(4,step)
    }

    @Test fun compatibilityRetryAndCompactionKeepEvidenceWithoutRunningToolsTwice() = runBlocking {
        val compacted = mutableListOf<String>()
        var executions = 0
        val read = ToolDefinition(JsonSchema.obj("query" to JsonSchema.string()),"查") {
            executions++
            JSONObject().put("blocks",JSONArray().put(JSONObject().put("id","B3")
                .put("title","海岛行程").put("body","资料".repeat(1000))))
        }
        val result = StructuredResultTool("finish","回答","",JsonSchema.obj()) { Unit }
        val history = JSONArray().put(JSONObject().put("role","user").put("content","海岛"))
        var step = 0
        runTaskAgent(AiConfig(model="test"),history,result,tools=mapOf("lookup" to read),
            batchReads=setOf("lookup"),onCompact={ compacted.add(it.id) },request={ _,_,body ->
                when (step++) {
                    0 -> throw AiHttpException(422,"unsupported")
                    1 -> {
                        assertFalse(body.getBoolean("parallel_tool_calls"))
                        assertEquals(history.toString(),body.getJSONArray("input").toString())
                        calls("lookup" to JSONObject().put("query","海岛"))
                    }
                    2 -> throw RequestContextLimitException()
                    else -> {
                        val messages = body.getJSONArray("input")
                        val past = JSONObject(messages.getJSONObject(1).getString("content"))
                            .getJSONArray("earlier_tool_results").getJSONObject(0)
                        assertTrue(past.getBoolean("truncated"))
                        assertEquals("海岛",past.getJSONObject("arguments").getString("query"))
                        assertTrue(past.getJSONObject("data").toString().contains("海岛行程"))
                        calls("finish" to JSONObject())
                    }
                }
            })
        assertEquals(listOf("call-1"),compacted)
        assertEquals(1,executions)
    }

    @Test fun actualChatRequestsFirstDifferAtTheCurrentQuestion() = runBlocking {
        JournalStore.message(context,true,"上周查过什么？")
        JournalStore.message(context,false,"港湾评审。")
        val requests = mutableListOf<JSONObject>()
        for (question in listOf("周一呢？","周二呢？")) {
            val turn = JournalTurn(question).also { it.now = now }
            JournalAgent.ask(context,question,AiConfig(model="gpt-6.3-astra"),turn=turn,
                request={ _,_,body -> requests.add(body); answer("查到了。") },progress={})
        }
        val (first,second) = requests
        assertEquals(first.getJSONArray("tools").toString(),second.getJSONArray("tools").toString())
        val a = first.getJSONArray("input")
        val b = second.getJSONArray("input")
        assertEquals(4,a.length())
        assertEquals(3,(0 until a.length()).first { a.get(it).toString() != b.get(it).toString() })
        fun current(input: JSONArray) = JSONObject(input.getJSONObject(3).getString("content"))
        assertEquals("周一呢？",current(a).getString("question"))
        assertEquals("周二呢？",current(b).getString("question"))
        assertEquals(current(a).put("question","").toString(),current(b).put("question","").toString())
    }

    @Test fun oversizedConversationRetainsRecentGoalCorrectionsAndLiveEvidence() = runBlocking {
        val id = JournalStore.put(db,null,at,EntryDraft("展览","预约周五下午"),null)
        JournalStore.message(context,true,"旧话题")
        JournalStore.message(context,false,"旧资料".repeat(500))
        JournalStore.message(context,true,"查展览的时间")
        repeat(4) { JournalStore.message(context,false,"结果 $it",listOf(id)) }
        val question = "我问的是预约时间。"
        val turn = JournalTurn(question).also { it.now = now }
        var step = 0
        JournalAgent.ask(context,question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            val input = body.getJSONArray("input")
            when (step++) {
                0 -> calls("search_journal" to JSONObject().put("query","展览"))
                1 -> {
                    assertTrue(input.toString().contains("旧话题"))
                    throw RequestContextLimitException()
                }
                else -> {
                    assertFalse(input.toString().contains("旧话题"))
                    assertTrue(input.toString().contains("查展览的时间"))
                    assertTrue(input.toString().contains("结果 3"))
                    val current = JSONObject(input.getJSONObject(input.length()-3).getString("content"))
                    assertTrue(current.getBoolean("history_compacted"))
                    assertEquals(question,current.getString("question"))
                    val block = body.output().getJSONArray("blocks").getJSONObject(0)
                    assertEquals("预约周五下午",block.getString("body"))
                    answer("周五下午。",block.getString("id"))
                }
            }
        })
        assertEquals(3,step)
    }

    @Test fun compactionKeepsTheLatestSelectedDateAfterMultipleBatches() = runBlocking {
        val receipts = TaskReceipts()
        for (i in 1..9) {
            val call = ToolCall("c$i",if (i <= 2) "resolve_search_date_range" else "search_sources",JSONObject())
            receipts.read(call,"scope$i") { JSONObject().put("index",i) }
            receipts.retain(JSONArray().put(JSONObject().put("call_id",call.id)))
        }
        val input = JSONArray()
        receipts.appendTo(input)
        val kept = JSONObject(input.getJSONObject(0).getString("content")).getJSONArray("earlier_tool_results")
        assertEquals(listOf("c2","c5","c6","c7","c8","c9"),List(kept.length()) { kept.getJSONObject(it).getString("call_id") })
    }

    @Test fun latestClarificationBelongsOnlyToTheActiveRequest() = runBlocking {
        val question = "查一下上次评审"
        val correction = "我说的是星港项目"
        JournalStore.message(context,true,question)
        val turn = JournalTurn(question)
        turn.history = ChatContext.load(context,question)
        JournalStore.message(context,false,"哪个项目？")
        JournalStore.message(context,true,correction)
        turn.clarify(correction)
        JournalAgent.ask(context,question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            val input = body.getJSONArray("input")
            assertEquals(3,input.length())
            assertEquals("assistant",input.getJSONObject(1).getString("role"))
            val current = JSONObject(input.getJSONObject(2).getString("content"))
            assertEquals(question,current.getString("question"))
            val task = current.getJSONObject("task_list").getJSONArray("tasks").getJSONObject(0)
            assertEquals(correction,task.getString("clarification"))
            assertFalse(input.getJSONObject(0).toString().contains(correction))
            answer("星港项目。")
        })
        assertEquals(correction,turn.history?.current?.text)
    }

    @Test fun mixedJournalAndSourceReadsShareNoUncommittedIds() = runBlocking {
        val id = JournalStore.put(db,null,at,EntryDraft("夜航","周六启程"),null)
        val code = JournalId.BLOCK.codes(db,listOf(id)).getValue(id)
        MemoryStore.save(context,MemorySegment("raw-one","session",at,at+1000,"夜航项目的首班船周六出发。"))
        val turn = JournalTurn("查夜航的出发安排，核对原话").also { it.now = now }
        var step = 0
        val reply = JournalAgent.ask(context,turn.question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            fun search() = JSONObject().put("query","夜航")
            when (step++) {
                0 -> calls("search_journal" to search(),"read_journal" to JSONObject().put("id",code),
                    "search_sources" to search(),"search_journal" to search())
                1 -> {
                    assertEquals(code,body.output(4).getJSONArray("blocks").getJSONObject(0).getString("id"))
                    assertTrue(body.output(3).has("error"))
                    val source = body.output(2).getJSONArray("sources").getJSONObject(0)
                    assertTrue(source.getString("id").startsWith("S"))
                    assertFalse(body.toString().contains("raw-one"))
                    assertEquals("already_loaded",body.output().getString("status"))
                    calls("read_source" to JSONObject().put("id",source.getString("id")),
                        "read_journal" to JSONObject().put("id",code))
                }
                else -> {
                    assertTrue(body.output(2).getString("text").contains("周六出发"))
                    assertEquals("周六启程",body.output().getString("body"))
                    answer("周六出发。",code)
                }
            }
        })
        assertEquals(3,step)
        assertEquals(listOf(id),reply.links)
    }

    @Test fun failedDateChangeNeverFallsBackToTheLastDayOrAllHistory() = runBlocking {
        JournalStore.put(db,null,at-86_400_000,EntryDraft("旧安排"),null)
        JournalStore.put(db,null,at,EntryDraft("新安排"),null)
        val turn = JournalTurn("查今天的安排").also { it.now = now }
        var step = 0
        JournalAgent.ask(context,turn.question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            fun range(date: String) = calls("resolve_search_date_range" to JSONObject().put("date",date))
            when (step++) {
                0 -> range("2026-11-19")
                1 -> range("2026-11-31")
                2 -> {
                    assertTrue(body.output().has("error"))
                    assertFalse(body.getJSONArray("tools").toString().contains("\"name\":\"search_journal\""))
                    calls("search_journal" to JSONObject())
                }
                3 -> {
                    assertTrue(body.output().has("error"))
                    answer("没有安排。")
                }
                4 -> {
                    assertTrue(body.output().getString("error").contains("日期范围未生效"))
                    range("2026-11-20")
                }
                5 -> calls("search_journal" to JSONObject())
                else -> {
                    assertEquals(1,body.output().getInt("total"))
                    val item = body.output().getJSONArray("blocks").getJSONObject(0)
                    assertEquals("新安排",item.getString("title"))
                    answer("新安排。",item.getString("id"))
                }
            }
        })
        assertEquals(7,step)
    }

    @Test fun lookupErrorsAndSuccessfulEmptyResultsAreDifferent() = runBlocking {
        val question = "有没有星港项目的日记？"
        var step = 0
        val reply = JournalAgent.ask(context,question,AiConfig(model="test"),progress={},request={ _,_,body ->
            when (step++) {
                0 -> calls("search_journal" to JSONObject().put("kind","unknown"))
                1 -> answer("没有日记。")
                2 -> {
                    assertTrue(body.output().getString("error").contains("均未成功"))
                    calls("search_journal" to JSONObject().put("query","星港"))
                }
                else -> {
                    assertEquals(0,body.output().getInt("total"))
                    answer("没有查到星港的日记。")
                }
            }
        })
        assertFalse(reply.taskFailed)
        assertEquals(4,step)
    }

    @Test fun nextTaskCanReopenTheExactEntryButCannotCiteTheLastTasksSnapshot() = runBlocking {
        val id = JournalStore.put(db,null,at,EntryDraft("星港评审","周三"),null)
        val turn = JournalTurn("查星港评审，再核对安排。").also { it.now = now }
        turn.planner {}.execute(parts("查星港评审","核对安排"))
        var step = 0
        var code = ""
        fun submit(text: String) = calls("answer_journal" to JSONObject().put("task_number",turn.index+1)
            .put("answer",text).put("links",JSONArray().put(code)))
        turn.runPending { active ->
            val answer = JournalAgent.ask(context,turn.question,AiConfig(model="test"),turn=active,progress={},request={ _,_,body ->
                when (step++) {
                    0 -> calls("search_journal" to JSONObject().put("query","星港"))
                    1 -> {
                        code = body.output().getJSONArray("blocks").getJSONObject(0).getString("id")
                        submit("周三。".repeat(300))
                    }
                    2 -> {
                        val data = JSONObject(body.getJSONArray("input").getJSONObject(0).getString("content"))
                        val prior = data.getJSONObject("task_list").getJSONArray("tasks").getJSONObject(0)
                        assertTrue(prior.getBoolean("result_truncated"))
                        assertEquals(code,prior.getJSONArray("linked_entries").getString(0))
                        assertFalse(data.toString().contains(id))
                        assertFalse(turn.checkpoint().toString().contains(id))
                        submit("周三。")
                    }
                    3 -> {
                        assertTrue(body.output().has("error"))
                        calls("read_journal" to JSONObject().put("id",code))
                    }
                    else -> {
                        assertEquals("改到周四",body.output().getString("body"))
                        submit("周四。")
                    }
                }
            })
            if (active.index == 0) JournalStore.put(db,JournalStore.blocks(db,id=id).single(),
                at,EntryDraft("星港评审","改到周四"),null)
            JournalTurn.Outcome("answered",answer.text,links=answer.links)
        }
        assertTrue(turn.finished)
        assertEquals(5,step)
    }

    @Test fun parallelReadsKeepTheWriteBoundToTheExactTargetAcrossAResend() = runBlocking {
        val selected = JournalStore.put(db,null,at,EntryDraft("复盘","北岸的项目总结"),null)
        val other = JournalStore.put(db,null,at+1,EntryDraft("复盘","南岸的项目总结"),null)
        val turn = JournalTurn("把北岸的项目总结那篇复盘改名为北岸复盘",autoApplyAtSend=true).also { it.now = now }
        JournalPermissions.setAutoApplyDangerous(context,true)
        var step = 0
        var target = ""
        var handle = ""
        val reply = JournalAgent.ask(context,turn.question,AiConfig(model="test"),turn=turn,progress={},request={ _,_,body ->
            when (++step) {
                1 -> calls("search_journal" to JSONObject().put("query","北岸"),
                    "search_journal" to JSONObject().put("query","南岸"))
                2 -> {
                    fun entry(back: Int) = body.output(back).getJSONArray("blocks").getJSONObject(0).getString("id")
                    target = entry(2)
                    calls("read_journal" to JSONObject().put("id",target),
                        "read_journal" to JSONObject().put("id",entry(1)))
                }
                3 -> calls("skill" to JSONObject().put("name","journal"))
                4 -> calls("update_journal" to JSONObject().put("block_id",target).put("title","北岸复盘"))
                5 -> {
                    handle = body.output().getString("action_id")
                    throw AiHttpException(502,"gateway")
                }
                6 -> {
                    assertEquals(handle,body.output().getString("action_id"))
                    assertTrue(JournalHistory.list(db,0).isEmpty())
                    calls("answer_journal" to JSONObject().put("action_id",handle)
                        .put("answer","北岸复盘").put("applied_answer","标题已改为北岸复盘。")
                        .put("links",JSONArray().put(target)))
                }
                else -> throw AssertionError("Unexpected request")
            }
        })
        assertTrue(reply.autoApplyAllowed)
        val model = JournalChatModel()
        model.handleAnswer(context,reply)
        assertNull(model.confirmation)
        assertEquals(1,JournalHistory.list(db,0).size)
        assertEquals("北岸复盘",JournalStore.blocks(db,id=selected).single().title)
        assertEquals("复盘",JournalStore.blocks(db,id=other).single().title)
    }
}
