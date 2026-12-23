package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.EntryDraft
import com.locusable.admh.data.memory.JournalWork
import com.locusable.admh.domain.memory.MemorySegment
import org.json.JSONArray
import org.json.JSONObject

/** A fragment never becomes a new source. Only the complete row may settle the queue. */
internal class JournalFragments(private val row: MemorySegment, reductions: Int) {
    private var offset = 0
    private var limit = JournalWork.TEXT_LIMIT
    private var end = boundary()
    var depth = 0
        private set

    init {
        repeat(reductions.coerceIn(0,6)) { shrink() }
    }

    val finished get() = offset == row.text.length
    val divided get() = offset > 0 || end < row.text.length

    private fun boundary(): Int {
        val text = row.text
        if (text.length - offset <= limit) return text.length
        val stop = minOf(offset + limit,text.length - 128)
        val cut = text.lastIndexOfAny(charArrayOf('。','！','？','\n','.', '!', '?'),stop - 1)
        if (cut >= offset + limit / 2) return cut + 1
        return if (text[stop].isLowSurrogate()) stop - 1 else stop
    }

    fun shrink(): Boolean {
        if (end - offset <= 512) return false
        depth++
        limit = (end - offset) / 2
        end = boundary()
        return true
    }

    fun current() = row.copy(text=row.text.substring(offset,end))
    fun advance() {
        offset = end
        end = boundary()
    }

    fun describe(previous: List<EntryDraft>) = JSONObject().put("offset",offset)
        .put("end_exclusive",end).put("length",row.text.length)
        .put("preceding_text",row.text.substring(maxOf(0,offset - 180),offset).dropWhile { it.isLowSurrogate() })
        .put("earlier_aspects",JSONArray(previous.withIndex().toList().takeLast(6).map { (index,draft) ->
            JSONObject().apply {
                if (index == previous.lastIndex) put("resume_topic",index + 1).put("resume_event",draft.change.group)
            }
                .put("event",draft.change.eventTitle).put("title",draft.title)
                .put("body",draft.body.takeLast(160).dropWhile { it.isLowSurrogate() })
        }))

    companion object {
        fun combine(earlier: List<EntryDraft>, next: List<EntryDraft>): List<EntryDraft> {
            if (earlier.isEmpty() || next.isEmpty()) return earlier + next
            val drafts = earlier.toMutableList()
            for (draft in next) {
                val index = draft.change.resumeTopic?.let { number ->
                    val i = number - 1
                    require(i == earlier.lastIndex) { "只能续接前片末尾的议题" }
                    val old = earlier[i]
                    require(old.change.group == draft.change.group && old.kind == draft.kind &&
                        old.mergeInto == draft.mergeInto && old.existingRoot == draft.existingRoot) { "前片议题归属不符" }
                    i
                } ?: if (draft.mergeInto != null) earlier.indexOfFirst { it.mergeInto == draft.mergeInto } else -1
                if (index < 0) {
                    drafts.add(draft)
                    continue
                }
                val old = drafts[index]
                val body = if (draft.change.replace) draft.body else
                    listOf(old.body,draft.body).filter(String::isNotBlank).distinct().joinToString("\n")
                require(body.length <= 4000) { "请精简当前方面的补充内容" }
                drafts[index] = draft.copy(body=body,sources=old.sources + draft.sources,
                    pages=old.pages + draft.pages,newPages=old.newPages + draft.newPages,
                    categories=old.categories + draft.categories,people=old.people + draft.people,
                    entities=(old.entities + draft.entities).distinct(),
                    change=draft.change.copy(replace=old.change.replace || draft.change.replace,
                        eventTitle=draft.change.eventTitle.ifBlank { old.change.eventTitle },
                        overview=draft.change.overview.ifBlank { old.change.overview },
                        previous=(old.change.previous + draft.change.previous).distinct(),
                        topicNumbers=old.change.topicNumbers + draft.change.topicNumbers,
                        linkedTopics=old.change.linkedTopics + draft.change.linkedTopics,
                        links=(old.change.links + draft.change.links).distinct()))
            }
            return drafts
        }
    }
}
