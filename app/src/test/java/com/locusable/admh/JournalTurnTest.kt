package com.locusable.admh

import com.locusable.admh.ai.AiConfig
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.TaskReceipts
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.application.memory.JournalTurn.Outcome
import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolCall
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JournalTurnTest {
    private fun parts(vararg items: String) = JSONObject().put("tasks", JSONArray(items.toList()))

    @Test fun refinementsAndRecoveryOnlyCheckOffActualSuccesses() = runBlocking {
        val turn = JournalTurn("处理日记并写摘要")
        assertNull(turn.checklist(12))
        val planner = turn.planner {}
        planner.execute(parts("读取日记","按话题拆分","写摘要"))
        val before = requireNotNull(turn.checklist(12))
        turn.complete(Outcome("answered","找到日记"))
        planner.execute(parts("检查原文","保存分组","检查关联"))
        assertEquals(3,before.tasks.size)
        assertEquals(0,before.done)
        turn.complete(Outcome("cancelled",""))
        turn.complete(Outcome("failed","分组失败"))
        val resumed = JournalTurn.resume(turn.question,turn.checkpoint())
        val plan = requireNotNull(resumed.checklist(12))
        assertEquals(listOf("读取日记","检查原文","保存分组","检查关联","写摘要"),plan.tasks)
        assertEquals(listOf(ChatPlan.Result.DONE,ChatPlan.Result.SKIPPED,ChatPlan.Result.FAILED),plan.results)
        assertEquals(1,plan.done)
        assertFalse(plan.finished)
        assertEquals("检查关联",resumed.current)
    }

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
                request = { _, _, request ->
                    val step = calls.size
                    val name = if (step == 0) JournalTurn.PLAN else result.id
                    assertTrue(request.getJSONArray("tools").toString().contains(name))
                    calls.add(name)
                    if (step == 1) assertTrue(request.toString().contains("pending"))
                    if (step == 2) assertTrue(request.toString().contains("task_number"))
                    if (step == 3) {
                        assertTrue(request.toString().contains("昨天开了周会"))
                        assertEquals("帮我记下护照在书房", turn.current)
                    }
                    val args = if (step == 0) parts("查昨天的日记，然后", "帮我记下护照在书房")
                        else JSONObject().put("task_number", if (step == 2) 1 else 2)
                    val call = JSONObject().put("type","function_call").put("name",name)
                        .put("call_id","call-$step").put("arguments",args.toString())
                    JSONObject().put("status","completed").put("output",JSONArray().put(call)).toString()
                })
            finished.add(output)
            if (it.index == 0) Outcome("answered", "昨天开了周会") else Outcome("applied", "已保存")
        }
        assertEquals(listOf("plan_tasks", "answer_journal", "answer_journal", "answer_journal"), calls)
        assertEquals(listOf("查昨天的日记，然后", "帮我记下护照在书房"), finished)
        assertTrue(turn.finished)
    }

    @Test fun confirmationPausesAndRetryOnlyRepeatsTheUnfinishedRequest() = runBlocking {
        for (status in listOf("cancelled", "applied", "failed")) {
            val turn = JournalTurn("给小康加别名小康哥；查今天的日记", true)
            turn.planner {}.execute(parts("给小康加别名小康哥；", "查今天的日记"))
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

    @Test fun modelCanExpandAFollowUpAndRefineOnlyTheCurrentStep() = runBlocking {
        val turn = JournalTurn("把刚才提到的都处理好，再告诉我结果", true)
        val planner = turn.planner {}
        planner.execute(parts("清理上轮列出的分类描述", "汇总实际修改"))
        planner.execute(parts("移除收纳分类的冗余说明", "保留阅读分类的排除规则并清理其余说明"))
        assertEquals(3, turn.size)
        assertEquals("移除收纳分类的冗余说明", turn.current)
        turn.complete(Outcome("applied", "ok"))
        val saved = turn.checkpoint()
        assertFalse(saved.has("ranges"))
        val resumed = JournalTurn.resume(turn.question, saved)
        assertFalse(resumed.autoApplyAtSend)
        assertEquals("保留阅读分类的排除规则并清理其余说明", resumed.current)
        val tasks = resumed.state()!!.getJSONArray("tasks")
        assertEquals("applied", tasks.getJSONObject(0).getString("status"))
        assertEquals("汇总实际修改", tasks.getJSONObject(2).getString("action"))
        assertEquals("pending", tasks.getJSONObject(2).getString("status"))
    }

    @Test fun duplicateOrBlankStepsCannotReplaceAPendingPlan() = runBlocking {
        val turn = JournalTurn("分开处理刚才那两项")
        val planner = turn.planner {}
        planner.execute(parts("先检查库存", "再核对账单"))
        turn.complete(Outcome("answered", "ok"))
        for (bad in listOf(parts("账单", "  "), parts("核对金额", " 核对金额 "), parts("先检查库存", "核对账单"))) {
            assertTrue(runCatching { planner.execute(bad) }.isFailure)
            assertEquals(2, turn.size)
            assertEquals("再核对账单", turn.current)
        }
    }

    @Test fun explicitListsCannotCollapseToOneButPlainQuestionsNeedNoPlanningRound() = runBlocking {
        val question = "1. 查询原文\n2. 查上周的日记"
        val turn = JournalTurn(question)
        assertTrue(runCatching { turn.planner {}.execute(parts(question)) }.isFailure)
        turn.planner {}.execute(parts("1. 查询原文", "2. 查上周的日记"))
        val inline = JournalTurn("1. 查询原文 2. 帮我记下护照在书房")
        inline.planner {}.execute(parts("1. 查询原文", "2. 帮我记下护照在书房"))
        inline.complete(Outcome("answered", "ok"))
        assertEquals("2. 帮我记下护照在书房", inline.current)
        val single = JournalTurn("小康昨天说了什么？")
        single.validateAnswer(JSONObject())
        assertNull(single.state())
        for (title in listOf("战争与和平","Search and Rescue","然后，继续")) {
            val lookup = JournalTurn("查《$title》昨天的记录")
            lookup.validateAnswer(JSONObject())
            assertNull(lookup.state())
        }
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
