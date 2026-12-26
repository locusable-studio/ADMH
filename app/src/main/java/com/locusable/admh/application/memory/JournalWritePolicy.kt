package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.mentionsEntity
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject

/** Validate the selected plan against the records read for this task. */
internal class JournalWritePolicy(
    private val turn: JournalTurn,
    private val read: Map<String, JournalBlock>,
    private val details: Map<String, JournalBlock>,
    private val uniqueTitle: (JournalBlock) -> Boolean,
) {
    private class Plan(val operation: String, arguments: JSONObject, read: Map<String, JournalBlock>) {
        // Bind each prepared operation to the records its tool validated, regardless of the lookup path.
        val targets = buildSet<String> {
            arguments.optString("block_id").takeIf(String::isNotEmpty)?.let(::add)
            arguments.optString("parent_id").takeIf(String::isNotEmpty)?.let(::add)
            arguments.optJSONArray("root_ids")?.journalIds()?.let(::addAll)
        }.associateWith { read[it] }

        val deletion = operation.startsWith("delete_")
    }

    private val plans = mutableMapOf<String, Plan>()
    private val uniqueMatches = mutableMapOf<String, JournalBlock>()

    private fun rememberMatch(output: JSONObject, count: String, items: String) {
        if (output.optInt(count, -1) != 1 || output.optBoolean("has_more")) return
        val rows = output.optJSONArray(items) ?: return
        if (rows.length() != 1) return
        val id = rows.getJSONObject(0).getString("id")
        read[id]?.let { uniqueMatches[id] = it }
    }

    fun guard(tools: Map<String, ToolDefinition<JSONObject>>) = tools.mapValues { (name, tool) ->
        when {
            name == JournalTurn.PLAN -> tool.copy(execute = { args ->
                tool.execute(args).also { plans.clear() }
            })
            name in setOf("search_journal", "search_todos", "search_subtopics") -> tool.copy(execute = { args ->
                tool.execute(args).also { rememberMatch(it, "total", "blocks") }
            })
            name == "search_category_entries" -> tool.copy(execute = { args ->
                tool.execute(args).also { rememberMatch(it, "entry_count", "entries") }
            })
            JournalToolRegistry.isProposal(name) -> tool.copy(execute = { args ->
                require(!turn.readOnly && turn.blockedBy == null) { "只能在可执行的写入项中准备修改。" }
                tool.execute(args).also { output ->
                    if (output.has("action_id")) {
                        plans[output.getString("action_id")] = Plan(name, args, read)
                    }
                }
            })
            else -> tool
        }
    }

    fun validate(id: String, answer: JournalAgent.Answer): JournalAgent.Answer {
        val plan = plans.remove(id)
        val unchecked = answer.copy(autoApplyAllowed = false, deletion = plan?.deletion == true)
        if (answer.choices.isNotEmpty() || !turn.autoApplyAtSend || answer.confirmation == null || plan == null) return unchecked
        fun verified(row: JournalBlock): Boolean {
            if (read[row.id] != row || details[row.id] != row) return false
            if (uniqueMatches[row.id] == row || uniqueTitle(row)) return true
            val code = turn.sources.blockCode(row.id) ?: row.id
            return mentionsEntity(turn.question, code) || mentionsEntity(turn.clarification.orEmpty(), code)
        }
        if (plan.targets.any { (id, row) -> row == null || read[id] != row }) return unchecked
        if (plan.operation.substringAfter('_') in setOf("journal","todo","subtopic") &&
            plan.targets.values.any { it == null || !verified(it) }) return unchecked
        if (plan.operation == "reorganize_events" && plan.targets.any { (id, row) -> details[id] != row }) return unchecked
        return unchecked.copy(autoApplyAllowed = true)
    }
}
