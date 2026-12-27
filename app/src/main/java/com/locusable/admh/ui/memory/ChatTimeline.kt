package com.locusable.admh.ui.memory

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.locusable.admh.data.memory.ChatLog
import com.locusable.admh.data.memory.ChatPlan
import com.locusable.admh.data.memory.JournalMessage
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ui.assistant.PreparedMarkdown
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val CHAT_PAGE_SIZE = 50

internal data class ChatHistory(
    val revision: Long,
    val messages: List<JournalMessage>,
    val answers: Map<Long, PreparedMarkdown>,
    val more: Boolean,
) {
    fun firstPage(): ChatHistory {
        if (messages.size <= CHAT_PAGE_SIZE) return this
        val recent = messages.take(CHAT_PAGE_SIZE)
        val ids = recent.mapTo(hashSetOf()) { it.id }
        return copy(messages = recent, answers = answers.filterKeys { it in ids }, more = true)
    }

    companion object {
        suspend fun prepare(revision: Long, batch: List<JournalMessage>, limit: Int, previous: ChatHistory?): ChatHistory {
            val rows = batch.take(limit)
            val answers = buildMap {
                for (row in rows) if (!row.user) {
                    put(row.id, PreparedMarkdown.prepare(row.text, previous?.answers?.get(row.id)))
                }
            }
            return ChatHistory(revision, rows, answers, batch.size > limit)
        }
    }
}

internal data class LiveReply(val request: Long = 0, val text: String = "", val steps: List<String> = emptyList(),
    val expanded: Boolean = false, val plan: ChatPlan? = null)

internal data class ChatGroup(val key: Any, val rows: List<JournalMessage>, val plan: ChatPlan?)

/** Newest first. Only receipts with the same original question belong to one checklist. */
internal fun chatGroups(messages: List<JournalMessage>, live: ChatPlan?): List<ChatGroup> = buildList {
    val receipts = messages.filter { it.plan != null }.groupBy { requireNotNull(it.plan).questionId }
    val displayed = mutableSetOf<Long>()
    fun checklist(plan: ChatPlan, head: JournalMessage? = null) {
        displayed.add(plan.questionId)
        val rows = receipts[plan.questionId].orEmpty().filter { it === head || it.plan?.review != true }
        add(ChatGroup("plan-${plan.questionId}", rows, plan))
    }
    if (live != null) checklist(live)
    messages.forEachIndexed { index, row ->
        val plan = row.plan
        when {
            plan == null -> add(ChatGroup(row.id, listOf(row), null))
            plan.questionId !in displayed -> checklist(plan, row)
            // Keep the clarification next to the user's answer, without repeating the old plan.
            plan.review && messages.getOrNull(index - 1)?.user == true ->
                add(ChatGroup(row.id, listOf(row), null))
        }
    }
}

/** Chat writes and reads share one presentation order. Markdown can finish out of order. */
internal class ChatTimeline {
    private val lock = Mutex()
    var history by mutableStateOf<ChatHistory?>(null)
        private set
    var live by mutableStateOf<LiveReply?>(null)
    var expanded by mutableStateOf(emptySet<Long>())
        private set

    fun toggle(id: Long) {
        expanded = if (id in expanded) expanded - id else expanded + id
    }

    fun leave() {
        history = history?.firstPage()
    }

    suspend fun refresh(context: Context, revision: Long, limit: Int) {
        val (previous, rows) = lock.withLock {
            history to SessionStore.readSnapshot(context) { JournalStore.messages(it,limit=limit+1) }
        }
        val next = ChatHistory.prepare(revision,rows,limit,previous)
        lock.withLock {
            // A local write or clear overtook this read. Its notification will load a fresh page.
            if (history === previous) history = next
        }
    }

    suspend fun commit(text: String, user: Boolean = false, finishLive: Boolean = true,
        persist: suspend () -> JournalMessage): JournalMessage {
        val prepared = if (user) null else PreparedMarkdown.prepare(text)
        return lock.withLock {
            // Once SQLite commits, publish that exact message before releasing readers.
            withContext(NonCancellable) {
                val row = persist()
                val previous = history
                val rows = previous?.messages.orEmpty()
                val updated = if (rows.any { it.id == row.id }) rows.map { if (it.id == row.id) row else it }
                    else listOf(row) + rows
                val answers = previous?.answers.orEmpty()
                history = ChatHistory(JournalStore.changes.value,updated,
                    if (prepared == null) answers else answers + (row.id to prepared),previous?.more ?: true)
                if (finishLive) {
                    if (live?.expanded == true && row.steps.isNotEmpty()) expanded = expanded + row.id
                    live = null
                }
                row
            }
        }
    }

    suspend fun saveSummary(context: Context, rows: List<JournalMessage>, summary: String,
        log: ChatLog? = null) = lock.withLock {
        val last = rows.first()
        val plan = requireNotNull(last.plan).copy(aiSummary = summary)
        val saved = JournalStore.write(context,index = false) {
            check(JournalStore.taskMessages(this,last) == rows)
            JournalStore.saveMessage(this,false,last.text,last.links,last.steps,last.id,plan,last.committed)
                .also { log?.append(this,"end") }
        }
        history = history?.let { page ->
            page.copy(messages = page.messages.map { if (it.id == saved.id) saved else it })
        }
    }

    suspend fun clear(context: Context) = lock.withLock {
        if (!JournalStore.clear(context)) return@withLock false
        history = ChatHistory(JournalStore.changes.value,emptyList(),emptyMap(),false)
        live = null
        expanded = emptySet()
        true
    }
}
