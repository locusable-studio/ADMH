package com.locusable.admh.application.memory

import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject

/** Only source references cross this boundary. Journal, edit and confirmation IDs stay untouched. */
internal class ChatSources {
    private val sources = LocalIds("S")
    private val sessions = LocalIds("A")

    private fun JSONObject.each(key: String, visit: JSONObject.() -> Unit) {
        val rows = optJSONArray(key) ?: return
        for (i in 0 until rows.length()) rows.getJSONObject(i).visit()
    }

    private fun JSONObject.references(convert: (String) -> String) {
        val ids = optJSONArray("source_ids") ?: return
        for (i in 0 until ids.length()) ids.put(i,convert(ids.getString(i)))
    }

    private fun JSONObject.source() {
        put("id",sources.code(getString("id")))
        put("session_id",sessions.code(getString("session_id")))
        put("duration_ms",getLong("ended_at") - getLong("started_at"))
        remove("started_at")
        remove("ended_at")
    }

    private fun JSONObject.mention() {
        if (!isNull("source_id")) put("source_id",sources.code(getString("source_id")))
    }

    fun tools(definitions: Map<String,ToolDefinition<JSONObject>>) = definitions.mapValues { (name,tool) ->
        when (name) {
            "read_source", "read_source_context", "resolve_datetime", "reorganize_events",
            "search_journal", "semantic_journal", "read_journal", "search_sources", "semantic_sources",
            "find_entity_mentions", "extract_journal_entities" -> tool.copy(execute = { args ->
                val request = when (name) {
                    "read_source", "read_source_context" -> JSONObject(args.toString()).put("id",sources.resolve(args.getString("id")))
                    "resolve_datetime" -> if (!args.has("source_id")) args else
                        JSONObject(args.toString()).put("source_id",sources.resolve(args.getString("source_id")))
                    "reorganize_events" -> JSONObject(args.toString()).apply {
                        each("events") { references(sources::resolve) }
                    }
                    else -> args
                }
                tool.execute(request).apply {
                    when (name) {
                        "search_journal", "semantic_journal" -> each("blocks") { references(sources::code) }
                        "read_journal" -> {
                            references(sources::code)
                            each("children") { references(sources::code) }
                        }
                        "search_sources", "read_source_context" -> {
                            mention()
                            each("sources") { source() }
                        }
                        "semantic_sources" -> each("matches") { source() }
                        "read_source" -> source()
                        "find_entity_mentions" -> each("candidates") { mention() }
                        "extract_journal_entities" -> each("sources") { mention() }
                    }
                }
            })
            else -> tool
        }
    }
}
