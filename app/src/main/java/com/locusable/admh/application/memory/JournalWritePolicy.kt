package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.mentionsEntity
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

/** Bind the intent check to the exact plan selected for this task. Never authorize from chat history. */
internal class JournalWritePolicy(
    private val turn: JournalTurn,
    private val read: Map<String, JournalBlock>,
    private val details: Map<String, JournalBlock>,
    private val uniqueTitle: (JournalBlock) -> Boolean,
) {
    private data class Plan(val operation: String, val arguments: JSONObject) {
        fun targets(): Set<String> = buildSet {
            arguments.optString("block_id").takeIf(String::isNotEmpty)?.let(::add)
            for (field in listOf("block_ids","root_ids")) {
                arguments.optJSONArray(field)?.journalIds()?.let(::addAll)
            }
            arguments.optJSONArray("assignments")?.let { rows ->
                for (i in 0 until rows.length()) add(rows.getJSONObject(i).getString("block_id"))
            }
        }

        val deletion get() = operation in setOf("delete_entity", "delete_category", "remove_entity_alias") ||
            operation == "change_vocabulary" && arguments.optString("operation") == "delete"
    }

    private val plans = mutableMapOf<String, Plan>()

    fun guard(tools: Map<String, ToolDefinition<JSONObject>>) = tools.mapValues { (name, tool) ->
        if (!JournalToolRegistry.isProposal(name)) tool else tool.copy(execute = { args ->
            val output = tool.execute(args)
            if (output.has("confirmation_id")) {
                plans[output.getString("confirmation_id")] = Plan(name, JSONObject(args.toString()))
            }
            output
        })
    }

    private fun JournalChange.describe(): JSONObject {
        val row = JSONObject().put("id", original.id).put("title", original.title)
        return when {
            newTitle == null -> row.put("action", "delete")
            replacements.isEmpty() -> row.put("action", "rename").put("new_title", newTitle)
            else -> row.put("action", "replace").put("replacements", JSONArray(replacements.map {
                JSONObject().put("field", it.field).put("before", it.before).put("after", it.after).put("all", it.all)
            }))
        }
    }

    suspend fun review(
        id: String,
        answer: JournalAgent.Answer,
        verify: suspend (JSONObject) -> Boolean,
    ): JournalAgent.Answer {
        val plan = plans.remove(id)
        val edits = answer.target?.let { listOf(JournalChange(it, answer.proposal)) } ?: answer.changes
        val manual = answer.copy(autoApplyAllowed = false, deletion = plan?.deletion == true || edits.any { it.newTitle == null })
        for (edit in edits) {
            if (edit.replacements.isNotEmpty()) {
                require(details[edit.original.id] == edit.original) { "请先用 read_journal 读取目标的完整正文，再提交替换。" }
            }
        }
        if (answer.choices.isNotEmpty() || (!answer.newNote && !turn.autoApplyAtSend)) return manual
        val change = when {
            answer.confirmation != null -> {
                if (plan == null || plan.targets().any { it !in details || details[it] != read[it] }) return manual
                JSONObject().put("operation", plan.operation).put("arguments", plan.arguments)
                    .put("title", answer.confirmation.title).put("detail", answer.confirmation.detail)
            }
            answer.newNote -> JSONObject().put("operation", "add_note").put("text", answer.proposal)
            edits.isNotEmpty() -> {
                for (edit in edits) {
                    val row = edit.original
                    if (read[row.id] != row || details[row.id] != row) return manual
                    if (!uniqueTitle(row) && !mentionsEntity(turn.current, row.id) &&
                        !mentionsEntity(turn.clarification.orEmpty(), row.id)) return manual
                }
                JSONObject().put("operation", "edit_entries").put("entries", JSONArray(edits.map { it.describe() }))
            }
            else -> return manual
        }
        val input = JSONObject().put("question", turn.question).put("task_number", turn.index + 1)
            .put("current", turn.current).put("clarification", turn.clarification).put("change", change)
        return manual.copy(autoApplyAllowed = verify(input))
    }
}
