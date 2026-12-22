package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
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
            for (field in listOf("block_ids","root_ids")) {
                arguments.optJSONArray(field)?.journalIds()?.let(::addAll)
            }
            arguments.optJSONArray("assignments")?.let { rows ->
                for (i in 0 until rows.length()) add(rows.getJSONObject(i).getString("block_id"))
            }
        }.associateWith { read[it] }

        val deletion = operation in setOf("delete_entity", "delete_category", "remove_entity_alias") ||
            operation == "change_vocabulary" && arguments.optString("operation") == "delete"
    }

    private val plans = mutableMapOf<String, Plan>()

    fun guard(tools: Map<String, ToolDefinition<JSONObject>>) = tools.mapValues { (name, tool) ->
        if (!JournalToolRegistry.isProposal(name)) tool else tool.copy(execute = { args ->
            val output = tool.execute(args)
            if (output.has("confirmation_id")) {
                plans[output.getString("confirmation_id")] = Plan(name, args, read)
            }
            output
        })
    }

    fun validate(id: String, answer: JournalAgent.Answer): JournalAgent.Answer {
        val plan = plans.remove(id)
        val edits = answer.target?.let { listOf(JournalChange(it, answer.proposal)) } ?: answer.changes
        val unchecked = answer.copy(autoApplyAllowed = false, deletion = plan?.deletion == true || edits.any { it.newTitle == null })
        for (edit in edits) {
            if (edit.replacements.isNotEmpty()) {
                require(details[edit.original.id] == edit.original) { "请先用 read_journal 读取目标的完整正文，再提交替换。" }
            }
        }
        if (answer.choices.isNotEmpty() || !turn.autoApplyAtSend) return unchecked
        when {
            answer.confirmation != null -> {
                if (plan == null || plan.targets.any { (id, row) -> row == null || read[id] != row }) return unchecked
                if (plan.operation == "reorganize_events" && plan.targets.any { (id, row) -> details[id] != row }) return unchecked
            }
            edits.isNotEmpty() -> {
                for (edit in edits) {
                    val row = edit.original
                    if (read[row.id] != row || details[row.id] != row) return unchecked
                    if (!uniqueTitle(row) && !mentionsEntity(turn.current, row.id) &&
                        !mentionsEntity(turn.clarification.orEmpty(), row.id)) return unchecked
                }
            }
            !answer.newNote -> return unchecked
        }
        return unchecked.copy(autoApplyAllowed = true)
    }
}
