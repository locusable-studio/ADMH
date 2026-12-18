package com.locusable.admh.ui.memory

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalNode

internal data class JournalTreeItem<T : JournalNode>(
    val block: T,
    val depth: Int = 0,
    val first: Boolean = true,
    val last: Boolean = true,
    val continuing: List<Int> = emptyList(),
    val children: Int = 0,
)

internal typealias JournalItem = JournalTreeItem<JournalBlock>

internal val JournalItem.expandable get() = children > 0 || (depth > 0 && block.body.isNotBlank())

internal fun <T : JournalNode> journalTree(
    blocks: List<T>, collapsed: Set<String>, rootId: String? = null,
): List<JournalTreeItem<T>> {
    val byParent = blocks.groupBy { it.parent }
    val roots = if (rootId != null) byParent[rootId].orEmpty() else {
        val ids = blocks.mapTo(hashSetOf()) { it.id }
        blocks.filter { it.parent !in ids }.asReversed()
    }
    return buildList {
        fun visit(group: List<T>, depth: Int, continuing: List<Int>) {
            group.forEachIndexed { index, block ->
                val children = byParent[block.id].orEmpty()
                val last = index == group.lastIndex
                add(JournalTreeItem(block, depth, index == 0, last, continuing, children.size))
                if (children.isNotEmpty() && block.id !in collapsed) {
                    val lines = if (depth in 1..5 && !last) continuing + depth else continuing
                    visit(children, depth + 1, lines)
                }
            }
        }
        if (rootId == null || rootId !in collapsed) visit(roots, if (rootId == null) 0 else 1, emptyList())
    }
}
