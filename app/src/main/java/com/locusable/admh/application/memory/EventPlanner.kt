package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.AspectState
import com.locusable.admh.data.memory.EntryDraft
import com.locusable.admh.domain.memory.MemorySegment

/** Only the event boundary in this submission or an existing ID defines membership. */
internal object EventPlanner {
    fun plan(changes: List<EntryDraft>, current: List<MemorySegment>,
        states: Map<String,AspectState>): List<EntryDraft> {
        val newIds = current.mapTo(hashSetOf()) { it.id }
        val groups = changes.filter { it.change.group != null }.groupBy { it.change.group }
        val parents = mutableMapOf<Int,Int>()
        return buildList {
            for (draft in changes) {
                require(draft.sources.any(newIds::contains)) { "每项变化必须有本批直接证据" }
                val change = draft.change
                val target = draft.mergeInto
                val group = change.group
                when {
                    target != null -> {
                        require(!change.replace || states.containsKey(target.id)) { "不能覆盖旧的手写内容" }
                        val rename = change.replace && target.parent == null && states[target.id]?.name.isNullOrBlank() &&
                            change.eventTitle.isBlank()
                        val update = if (rename) draft.copy(change=change.copy(eventTitle=draft.title)) else draft
                        update.forCommit()
                        add(update)
                    }
                    change.replace -> throw IllegalArgumentException("更正应指明已有议题")
                    draft.existingRoot != null -> add(draft)
                    group == null -> error("Missing event")
                    else -> {
                        val topics = groups.getValue(group)
                        if (topics.size == 1) {
                            val title = change.eventTitle
                            add(if (title.isBlank() || draft.kind == "todo" || draft.categories.isNotEmpty()) draft
                                else draft.copy(title=title,body=draft.body.ifBlank { draft.title },
                                    change=change.copy(aspect=draft.title)))
                        } else {
                            val parent = parents.getOrPut(group) {
                                val title = topics.lastOrNull { it.change.eventTitle.isNotBlank() }?.change?.eventTitle
                                require(!title.isNullOrBlank()) { "多个议题请提供共同事件的 title" }
                                val index = size
                                add(EntryDraft(title,sources=topics.flatMapTo(linkedSetOf()) { it.sources }))
                                index
                            }
                            add(draft.copy(parentIndex=parent))
                        }
                    }
                }
            }
        }
    }
}
