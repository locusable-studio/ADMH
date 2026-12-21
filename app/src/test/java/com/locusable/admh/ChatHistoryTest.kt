package com.locusable.admh

import com.locusable.admh.data.memory.JournalMessage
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
