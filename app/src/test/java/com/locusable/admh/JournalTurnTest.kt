package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskReceipts
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.application.memory.JournalTurn.Outcome
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolCall
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalTurnTest {
    private fun parts(vararg items: String) = JSONObject().put("tasks", JSONArray(items.toList()))

    @Test fun earlyOrOutOfOrderAnswerCannotEndTwoRequests() = runBlocking {
        val turn = JournalTurn("查昨天的日记，然后帮我记下护照在书房")
        val calls = mutableListOf<String>()
        val result = StructuredResultTool("answer_journal", "reply", "",
            JsonSchema.obj("task_number" to JSONObject().put("type", "integer"))) {
            turn.validateAnswer(it)
            turn.current
        }
        val finished = mutableListOf<String>()
        turn.runPending {
            val input = JSONObject().put("question", it.question).put("task_list", it.state())
            val output = runTaskAgent(AiConfig(model = "test"), JSONArray().put(input), result,
                tools = mapOf(JournalTurn.PLAN to it.planner { assertEquals(2, it) }),
                availableTools = { emptyList() },
                requiredTool = { JournalTurn.PLAN.takeIf { turn.needsPlan } },
                request = { _, _, request ->
                    val name = request.getJSONArray("tools").getJSONObject(0).getString("name")
                    val step = calls.size
                    calls.add(name)
                    if (step == 1) assertTrue(request.toString().contains("pending"))
                    if (step == 2) assertTrue(request.toString().contains("task_number"))
                    if (step == 3) {
                        assertTrue(request.toString().contains("昨天开了周会"))
                        assertTrue(turn.canAddNote())
                    }
                    val args = if (step == 0) parts("查昨天的日记", "帮我记下护照在书房")
                        else JSONObject().put("task_number", if (step == 2) 1 else 2)
                    val call = JSONObject().put("type","function_call").put("name",name)
                        .put("call_id","call-$step").put("arguments",args.toString())
                    JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
                })
            finished.add(output)
            if (it.index == 0) Outcome("answered", "昨天开了周会") else Outcome("applied", "已保存")
        }
        assertEquals(listOf("plan_tasks", "answer_journal", "answer_journal", "answer_journal"), calls)
        assertEquals(listOf("查昨天的日记", "帮我记下护照在书房"), finished)
        assertTrue(turn.finished)
    }

    @Test fun confirmationPausesAndRetryOnlyRepeatsTheUnfinishedRequest() = runBlocking {
        for (status in listOf("cancelled", "applied", "failed")) {
            val turn = JournalTurn("给小康加别名小康哥；查今天的日记", true)
            turn.planner {}.execute(parts("给小康加别名小康哥", "查今天的日记"))
            val attempts = mutableListOf<Int>()
            turn.runPending { attempts.add(it.index); null }
            assertEquals(0, turn.index)
            assertTrue(turn.hasNext)
            turn.complete(Outcome(status, "result"))
            assertFalse(turn.hasNext)
            assertTrue(runCatching {
                turn.runPending { attempts.add(it.index); throw java.io.IOException("offline") }
            }.isFailure)
            turn.runPending {
                attempts.add(it.index)
                val tasks = it.state()!!.getJSONArray("tasks")
                assertEquals(status, tasks.getJSONObject(0).getString("status"))
                assertEquals("in_progress", tasks.getJSONObject(1).getString("status"))
                Outcome("answered", "今天有三条日记")
            }
            assertEquals(listOf(0, 1, 1), attempts)
            assertTrue(turn.finished)
        }
    }

    @Test fun onlyVerbatimOrderedRequestsCanBecomeTasks() = runBlocking {
        val turn = JournalTurn("先查日记，然后不要记下地址")
        val tool = turn.planner {}
        for (args in listOf(parts("先查日记"), parts("先查日记","记下地址"),
            parts("先查日记", "不要", "记下地址"), parts("不要记下地址", "先查日记"), parts("删除日记"))) {
            assertTrue(runCatching { tool.execute(args) }.isFailure)
            assertFalse(turn.planned)
        }
        tool.execute(parts("先查日记", "不要记下地址"))
        assertTrue(runCatching { tool.execute(parts("先查日记", "不要记下地址")) }.isFailure)
        turn.complete(Outcome("answered", "ok"))
        assertFalse(turn.canAddNote())
        val quoted = JournalTurn("查今天，举例，帮我记下地址")
        quoted.planner {}.execute(parts("查今天，举例", "帮我记下地址"))
        quoted.complete(Outcome("answered", "ok"))
        assertFalse(quoted.canAddNote())
        val negative = JournalTurn("先查日记，不要再记下地址")
        assertTrue(runCatching { negative.planner {}.execute(parts("先查日记，不要", "再记下地址")) }.isFailure)
    }

    @Test fun separateQuestionsDoNotAuthorizeOrBlockANoteInAnotherSentence() = runBlocking {
        suspend fun allowed(first: String, separator: String, second: String): Boolean {
            val turn = JournalTurn(first + separator + second)
            turn.planner {}.execute(parts(first, second))
            turn.complete(Outcome("answered","ok"))
            return turn.canAddNote()
        }
        assertTrue(allowed("查他说过什么", "；", "帮我记下钥匙在书房"))
        assertTrue(allowed("查他说过什么", "，然后", "帮我记下钥匙在书房"))
        assertTrue(allowed("Find what she said", "; ", "and add a note about the keys"))
        assertTrue(allowed("查日记", "，", "并帮我记下钥匙在书房"))
        assertFalse(allowed("如果下雨", "，", "帮我记下取消行程"))
        assertFalse(allowed("查今天，举例", "：\n", "帮我记下取消行程"))
        assertFalse(allowed("他说", "，", "帮我记下地址"))
        assertFalse(allowed("查他说过什么", "；", "如果下雨请记下取消行程"))
        assertFalse(allowed("查今天", "；", "不要记下地址"))
    }

    @Test fun explicitListsCannotCollapseToOneButPlainQuestionsNeedNoPlanningRound() = runBlocking {
        val question = "1. 查询原文\n2. 查上周的日记"
        val turn = JournalTurn(question)
        assertTrue(turn.needsPlan)
        assertTrue(runCatching { turn.planner {}.execute(parts(question)) }.isFailure)
        turn.planner {}.execute(parts("1. 查询原文", "2. 查上周的日记"))
        val inline = JournalTurn("1. 查询原文 2. 帮我记下护照在书房")
        inline.planner {}.execute(parts("1. 查询原文", "2. 帮我记下护照在书房"))
        inline.complete(Outcome("answered", "ok"))
        assertTrue(inline.canAddNote())
        val single = JournalTurn("小康昨天说了什么？")
        assertFalse(single.needsPlan)
        single.validateAnswer(JSONObject())
        assertNull(single.state())
        assertFalse(JournalTurn("我们增加 小林 的实体和关联").needsPlan)
        assertTrue(JournalTurn("把小康改名为康明并加别名康哥").needsPlan)
        assertTrue(JournalTurn("Search today's entries and add a note").needsPlan)
    }

    @Test fun compactingAConversationRetainsAllPendingTasks() = runBlocking {
        val receipts = TaskReceipts()
        val checklist = "x".repeat(1400) + "还有第二个任务"
        for (index in 0..7) {
            val call = ToolCall("$index", if (index == 0) JournalTurn.PLAN else "search",
                JSONObject().put("i",index))
            receipts.read(call, "") { JSONObject().put("result", if (index == 0) checklist else "read") }
            receipts.retain(JSONArray().put(JSONObject().put("call_id", call.id)))
        }
        val input = JSONArray()
        receipts.appendTo(input)
        assertTrue(input.toString().contains(checklist))
    }
}
