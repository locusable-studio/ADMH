package com.locusable.admh.application.conversation

import android.content.Context
import com.locusable.admh.domain.conversation.ConversationToolStep
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal object ChatPreview {
    data class Draft(val sourceId: String, val revision: Int, val text: String, val reasoningSummary: String = "",
        val toolSteps: List<ConversationToolStep> = emptyList(), val compactingHistory: Boolean = false)
    private data class Entry(val stream: Stream, val draft: Draft)

    private val drafts = MutableStateFlow<Map<Pair<String, String>, Entry>>(emptyMap())

    fun observe(context: Context): kotlinx.coroutines.flow.Flow<List<Draft>> {
        val path = context.filesDir.absolutePath
        return drafts.map { entries ->
            entries.filterKeys { it.first == path }.values.map { it.draft }
        }.distinctUntilChanged()
    }

    fun start(context: Context, sourceId: String, revision: Int, reasoningSummary: String): Stream {
        val key = context.filesDir.absolutePath to sourceId
        return Stream(key).also { stream ->
            drafts.update { it + (key to Entry(stream, Draft(sourceId, revision, "", reasoningSummary))) }
        }
    }

    class Stream(private val key: Pair<String, String>) {
        fun publish(text: String, reasoningSummary: String, toolSteps: List<ConversationToolStep>) = drafts.update { current ->
            val entry = current[key]
            if (entry?.stream === this) current + (key to entry.copy(draft = entry.draft.copy(
                text = text, reasoningSummary = reasoningSummary, toolSteps = toolSteps))) else current
        }

        fun setCompactingHistory(compacting: Boolean) = drafts.update { current ->
            val entry = current[key]
            if (entry?.stream === this) current + (key to entry.copy(draft = entry.draft.copy(
                compactingHistory = compacting))) else current
        }

        fun close() = drafts.update { if (it[key]?.stream === this) it - key else it }
    }
}
