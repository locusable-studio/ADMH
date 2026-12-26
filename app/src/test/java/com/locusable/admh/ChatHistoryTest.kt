package com.locusable.admh

import com.locusable.admh.data.memory.ChatActivity
import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.data.memory.JournalMessage
import com.locusable.admh.ui.memory.chatGroups
import com.locusable.admh.ui.memory.ChatHistory
import com.locusable.admh.ui.memory.ChatTimeline
import com.locusable.admh.ui.memory.LiveReply
import com.mikepenz.markdown.model.State
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ChatHistoryTest {
    private fun message(id: Long, text: String, user: Boolean = false) =
        JournalMessage(id, user, text, emptyList(), emptyList(), id)

    @Test fun oneChecklistReplacesLiveAndCommittedRowsWithoutGroupingIndependentTurns() {
        val request = message(1, "整理日记", true)
        val start = ChatPlan(1, listOf("读取日记","按话题分组"), emptyList())
        val first = start.recorded(ChatPlan.Result.DONE)
        val last = first.recorded(ChatPlan.Result.DONE).copy(aiSummary = "从三篇日记中整理出了两件事。")
        val a = message(2, "第一项").copy(plan = first)
        val b = message(3, "第二项").copy(plan = last)
        val live = chatGroups(listOf(request), start).first()
        val mid = chatGroups(listOf(a, request), first).first()
        val end = chatGroups(listOf(b, a, request), null)
        assertEquals(live.key, mid.key)
        assertEquals(live.key, end.first().key)
        assertEquals(2, end.size)
        assertEquals(listOf(b,a), end.first().rows)
        assertNull(mid.plan?.aiSummary)
        assertEquals("从三篇日记中整理出了两件事。",end.first().plan?.aiSummary)
        val next = start.copy(questionId = 5)
        val groups = chatGroups(listOf(message(6, "第二项").copy(plan = next), message(5, "整理日记", true),
            message(4, "旧回答"), b, a, request), null)
        assertEquals(listOf(1,1,1,2,1), groups.map { it.rows.size })
        val clarified = chatGroups(listOf(message(3, "按日期",true), a.copy(plan=first.copy(review=true)), request),first)
        assertEquals(4,clarified.map { it.key }.distinct().size)
        assertEquals(1,clarified.count { it.plan != null })
        assertEquals(listOf(0,1,1,1),clarified.map { it.rows.size })
        val followUp = message(4,"按会议分组",true)
        val review = message(3,"按日期还是会议？").copy(plan = first.copy(review=true))
        val completed = chatGroups(listOf(b.copy(id=5),followUp,review,a,request),null)
        assertEquals(listOf(5L,2L),completed.first().rows.map { it.id })
        assertEquals(listOf(followUp,review,request),completed.drop(1).map { it.rows.single() })
        assertEquals(1, completed.count { it.plan != null })
    }

    @Test fun activityRoundTripsAndOldPlainTextRemainsReadable() {
        val plan = ChatPlan(17, listOf("检查原文","更新摘要"),listOf(ChatPlan.Result.DONE))
        assertFalse(ChatPlan.isSentence("第一步。第二步。"))
        assertFalse(ChatPlan.isSentence("First step.\nSecond step."))
        assertTrue(ChatPlan.isSentence("费用为 2.5 元。"))
        val last = plan.recorded(ChatPlan.Result.DONE).copy(aiSummary = "已核对并更新总费用为 2.5 元。")
        assertEquals(last,ChatActivity.decode(ChatActivity(emptyList(),last).encode()).plan)
        val steps = listOf("读取多行\n活动", "写入「试运行」")
        for (activity in listOf(ChatActivity(steps,plan),ChatActivity(steps,last,true),ChatActivity(steps,null,true))) {
            assertEquals(activity,ChatActivity.decode(activity.encode()))
        }
        assertEquals(ChatActivity(listOf("旧步骤","保留"),null),ChatActivity.decode("旧步骤\n\n保留"))
        assertNull(ChatActivity.decode("ADMH:chat-plan:1:broken").plan)
        assertFalse(ChatActivity.decode("""ADMH:chat-plan:1:{"question":1,"tasks":["甲","乙"],"results":["DONE"],"steps":["写入"],"review":false}""").committed)
        for (result in listOf(ChatPlan.Result.SKIPPED, ChatPlan.Result.FAILED)) {
            val incomplete = plan.recorded(result)
            assertFalse(incomplete.successful)
            assertTrue(incomplete.finished)
            assertNull(incomplete.aiSummary)
            assertEquals(1,incomplete.done)
        }
    }

    @Test fun historyIncludesCompleteMarkdownBeforeFirstLayout() = runBlocking {
        val answer = "## 进展\n\n" + "长段落。".repeat(600) + "\n\n**最新结论**"
        val rows = listOf(message(3, answer), message(2, "提问", true), message(1, "旧回答"))
        val page = ChatHistory.prepare(1, rows, 2, null)
        assertTrue(page.more)
        assertEquals(rows.take(2), page.messages)
        assertEquals(setOf(3L), page.answers.keys)
        val state = page.answers.getValue(3).state as State.Success
        assertEquals(answer, state.content)
        assertEquals(answer.length, state.node.endOffset)
    }

    @Test fun committedReplyReplacesPreviewInOneStepAndKeepsExpansion() = runBlocking {
        val timeline = ChatTimeline()
        val question = message(1, "原型什么时候交付？", true)
        val answer = message(2, "**周五上午**").copy(steps = listOf("查询日记"))
        timeline.commit(question.text,user=true) { question }
        timeline.live = LiveReply(1,answer.text,answer.steps,expanded=true)
        timeline.commit(answer.text) {
            assertEquals(answer.text, timeline.live?.text)
            assertEquals(listOf(question),timeline.history?.messages)
            answer
        }
        assertNull(timeline.live)
        assertEquals(listOf(answer,question),timeline.history?.messages)
        assertTrue(answer.id in timeline.expanded)
        assertEquals(answer.text,timeline.history?.answers?.get(answer.id)?.content)
    }

    @Test fun reportsUpdateOneRowWithoutCollapsingEqualRepliesFromAnotherTurn() = runBlocking {
        val timeline = ChatTimeline()
        val earlier = message(4,"已保存")
        val receipt = message(6,"已保存")
        for (row in listOf(earlier,message(5,"再记一条",true),receipt))
            timeline.commit(row.text,user=row.user) { row }
        val next = LiveReply(2,"下一项")
        timeline.live = next
        val report = receipt.copy(text="已保存第二条")
        timeline.commit(report.text,finishLive=false) { report }
        assertEquals(listOf(6L,5L,4L),timeline.history?.messages?.map { it.id })
        assertEquals(report.text,timeline.history?.answers?.get(6L)?.content)
        assertEquals(earlier.text,timeline.history?.answers?.get(4L)?.content)
        assertEquals(next,timeline.live)
    }

    @Test fun refreshingReusesOnlyUnchangedAnswers() = runBlocking {
        val rows = listOf(message(2, "**结论**"), message(1, "旧内容"))
        val before = ChatHistory.prepare(1, rows, 50, null)
        val after = ChatHistory.prepare(2, listOf(rows.first(), message(1, "新内容")), 50, before)
        assertSame(before.answers[2], after.answers[2])
        assertEquals("新内容", after.answers.getValue(1).content)
        val cleared = ChatHistory.prepare(3, emptyList(), 50, after)
        assertTrue(cleared.answers.isEmpty() && cleared.messages.isEmpty())
    }

    @Test fun onlyLatestPageIsRetainedAfterReadingOlderMessages() = runBlocking {
        val rows = (60L downTo 1L).map { message(it, "记录 $it", it % 2 == 0L) }
        val history = ChatHistory.prepare(1, rows, 100, null)
        assertFalse(history.more)
        val page = history.firstPage()
        assertTrue(page.more)
        assertEquals(rows.take(50), page.messages)
        assertEquals(page.messages.filterNot { it.user }.map { it.id }.toSet(), page.answers.keys)
    }
}
