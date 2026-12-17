package com.locusable.admh.ui.memory

import com.locusable.admh.data.memory.JournalBlock

internal data class JournalItem(
    val block: JournalBlock,
    val depth: Int = 0,
    val first: Boolean = true,
    val last: Boolean = true,
    val continuing: List<Int> = emptyList(),
    val children: Int = 0,
) {
    val expandable get() = children > 0 || (depth > 0 && block.body.isNotBlank())
}

internal fun journalTree(blocks: List<JournalBlock>, collapsed: Set<String>, rootId: String? = null): List<JournalItem> {
    val byParent = blocks.groupBy { it.parent }
    val roots = if (rootId != null) byParent[rootId].orEmpty() else {
        val ids = blocks.mapTo(hashSetOf()) { it.id }
        blocks.filter { it.parent !in ids }.asReversed()
    }
    return buildList {
        fun visit(group: List<JournalBlock>, depth: Int, continuing: List<Int>) {
            group.forEachIndexed { index, block ->
                val children = byParent[block.id].orEmpty()
                val last = index == group.lastIndex
                add(JournalItem(block, depth, index == 0, last, continuing, children.size))
                if (children.isNotEmpty() && block.id !in collapsed) {
                    val lines = if (depth in 1..5 && !last) continuing + depth else continuing
                    visit(children, depth + 1, lines)
                }
            }
        }
        if (rootId == null || rootId !in collapsed) visit(roots, if (rootId == null) 0 else 1, emptyList())
    }
}
