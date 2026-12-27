package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.memory.JournalId
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

/** Only typed record fields cross the boundary. Never rewrite user text or confirmation handles. */
internal class ChatSources(private val linkedEntries: () -> Map<String,String> = { emptyMap() }) {
    private val refs = JournalRefs()

    fun blockCode(id: String) = refs.knownCode(JournalId.BLOCK,id)

    private fun type(field: String) = when (field) {
        "block_id","parent_id","subject_block_id","root_ids","child_ids","links" -> JournalId.BLOCK
        "source_id","source_ids" -> JournalId.SOURCE
        "session_id" -> JournalId.SESSION
        "entity_id","entity_ids","from_entity_id","to_entity_id","add_entity_id","remove_entity_id" -> JournalId.PAGE
        "category_id","category_ids","excluded_ids" -> JournalId.CATEGORY
        else -> null
    }

    private fun visit(row: JSONObject, kind: JournalId?, convert: (JournalId,String) -> String) {
        for (key in row.keys().asSequence().toList()) {
            val idType = if (key == "id") kind else type(key)
            when (val value = row.opt(key)) {
                is String -> if (idType != null && value.isNotBlank()) row.put(key,convert(idType,value))
                is JSONObject -> visit(value,if (key == "speaker") JournalId.SPEAKER else null,convert)
                is JSONArray -> for (i in 0 until value.length()) {
                    when (val item = value.opt(i)) {
                        is String -> if (idType != null) value.put(i,convert(idType,item))
                        is JSONObject -> visit(item,when (key) {
                            "blocks","children","references","backlinks","entries","changes" -> JournalId.BLOCK
                            "sources","matches" -> JournalId.SOURCE
                            else -> null
                        },convert)
                    }
                }
            }
        }
    }

    private fun kind(name: String) = when (name) {
        "read_source","read_source_context" -> JournalId.SOURCE
        "read_journal","read_todo","read_subtopic" -> JournalId.BLOCK
        else -> null
    }

    fun restore(args: JSONObject, name: String = "answer_journal") =
        JSONObject(args.toString()).also { row ->
            val kind = kind(name)
            // A prior answer is a pointer for re-reading, never a current citation or write target.
            if (kind == JournalId.BLOCK) {
                val code = row.getString("id")
                row.put("id",linkedEntries()[code] ?: refs.resolve(kind,code))
            } else visit(row,kind,refs::resolve)
        }

    private suspend fun expose(context: Context, name: String, result: JSONObject): JSONObject {
        val needed = mutableMapOf<JournalId,MutableSet<String>>()
        visit(result,kind(name)) { type,id ->
            needed.getOrPut(type) { mutableSetOf() }.add(id)
            id
        }
        if (needed.isNotEmpty()) SessionStore.readSnapshot(context) { db ->
            for ((type,ids) in needed) refs.include(db,type,ids)
        }
        visit(result,kind(name),refs::code)
        fun compact(row: JSONObject) {
            row.put("duration_ms",row.getLong("ended_at") - row.getLong("started_at"))
            row.remove("started_at")
            row.remove("ended_at")
        }
        if (name == "read_source") compact(result)
        if (name in setOf("search_sources","read_source_context","semantic_sources")) {
            val rows = result.getJSONArray(if (name == "semantic_sources") "matches" else "sources")
            for (i in 0 until rows.length()) compact(rows.getJSONObject(i))
        }
        return result
    }

    fun tools(context: Context, definitions: Map<String,ToolDefinition<JSONObject>>) = definitions.mapValues { (name,tool) ->
        tool.after { _,output -> expose(context,name,output) }.before { restore(it,name) }
    }
}
