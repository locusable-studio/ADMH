package com.locusable.admh.application.memory

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import org.json.JSONObject

/** Reduce optional history on a context error before reducing the ordered transcript prefix. */
internal enum class HistoryBudget(val level: Int, val tokens: Int, val bodyChars: Int, val pageLimit: Int, val outputTokens: Int) {
    FULL(0, ContextTokens.CONTEXT_WINDOW / 2, Int.MAX_VALUE, Int.MAX_VALUE, ContextTokens.DEFAULT_TASK_OUTPUT_TOKENS),
    BRIEF(1, 6_000, 240, 10, 4096),
    MINIMAL(2, 1600, 160, 3, 2048);

    fun excerpt(text: String): String {
        if (text.length <= bodyChars) return text
        val half = bodyChars / 2
        return text.take(half).dropLastWhile { it.isHighSurrogate() } + "…" +
            text.takeLast(half).dropWhile { it.isLowSurrogate() }
    }
}

/** Selection, permissions and commit checks share the same event snapshot. */
internal class JournalContext private constructor(
    val families: Map<String,List<JournalBlock>>,
    val existing: Map<String,JournalBlock>,
    val states: Map<String,AspectState>,
    val evidence: Map<String,List<String>>,
    val memberships: Map<String,Map<String,String>>,
    val lastSources: Map<String,MemorySegment?>,
    val recalledPages: List<String>,
    private val start: Long,
    private val firstAt: Long,
    private val resumable: Set<String>,
    private val budget: HistoryBudget,
) {
    fun truncated(block: JournalBlock) = block.body.length > budget.bodyChars

    fun editable(block: JournalBlock): Boolean {
        val last = lastSources[block.parent ?: block.id] ?: return false
        return block.id in resumable && block.at >= start && firstAt - last.endedAt < JournalEvents.GAP_MILLIS &&
            !evidence[block.id].isNullOrEmpty() && block.allowsExtraction(states[block.id])
    }

    fun prior(refs: JournalInput): List<JSONObject> = existing.values.map { block ->
        val body = budget.excerpt(block.body)
        refs.prior(block,lastSources[block.id],memberships[block.id].orEmpty())
            .put("aspect",states[block.id]?.name)
            .put("read_only",!editable(block))
            .apply { if (body != block.body) put("body",body).put("truncated",true) }
    }

    companion object {
        fun select(db: SQLiteDatabase, start: Long, firstAt: Long, queries: List<FloatArray>,
            budget: HistoryBudget, resumable: Set<String>): JournalContext {
            val candidates = JournalRecall.candidates(db,start,firstAt,queries)
            val families = linkedMapOf<String,List<JournalBlock>>()
            val selected = linkedMapOf<String,JournalBlock>()
            var remaining = budget.tokens
            val visited = hashSetOf<String>()
            for (candidate in candidates) {
                if (remaining <= 0) break
                var root = JournalStore.blocks(db,id=candidate,recordedOnly=true).singleOrNull() ?: continue
                while (root.parent != null && visited.add(root.id)) {
                    root = JournalStore.blocks(db,id=root.parent,recordedOnly=true).singleOrNull() ?: break
                }
                if (root.parent != null || !visited.add(root.id)) continue
                val members = listOf(root) + JournalStore.blocks(db,descendantOf=root.id,limit=Int.MAX_VALUE)
                if (members.any { it.at > firstAt }) continue
                // An event is atomic. Never omit individual siblings to make another event fit.
                val cost = members.sumOf { ContextTokens.count(it.title + budget.excerpt(it.body)) + 180 }
                if (cost > remaining) continue
                remaining -= cost
                if (root.at >= start) families[root.id] = members
                for (block in members) selected[block.id] = block
            }
            val states = selected.values.mapNotNull { block ->
                JournalEvents.state(db,block)?.let { block.id to it }
            }.toMap()
            val evidence = selected.mapValues { JournalStore.aiSourceEnds(db,it.key) }
            val last = evidence.mapValues { (_,ends) ->
                ends.maxByOrNull { it.value }?.let { MemoryStore.readForAi(db,it.key) }
            }
            return JournalContext(families,selected,states,evidence.mapValues { it.value.keys.toList() },
                JournalCategories.links(db,selected.keys),last,JournalRecall.pages(db,queries),start,firstAt,resumable,budget)
        }
    }
}
