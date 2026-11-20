package com.locusable.admh.application.agent

import com.locusable.admh.ai.ResponsesOutput
import com.locusable.admh.agent.ContextTokens
import com.locusable.admh.ai.AiHttpException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal object SessionCompaction {
    private const val CONTEXT_WINDOW = ContextTokens.CONTEXT_WINDOW
    private const val HEADROOM = ContextTokens.COMPACTION_HEADROOM

    private data class Node(val position: Int, val message: JSONObject)

    private fun surface(log: JSONArray): MutableList<Node> {
        val nodes = mutableListOf<Node>()
        for (position in 0 until log.length()) {
            val event = log.getJSONObject(position)
            val replacement = event.optJSONObject("surface_replace")
            if (replacement != null) {
                val start = nodes.indexOfFirst { it.position == replacement.getInt("start") }
                val end = nodes.indexOfFirst { it.position == replacement.getInt("end") }
                require(start >= 0 && end >= start)
                val sources = replacement.getJSONArray("sources")
                require(end - start + 1 == sources.length())
                require((start..end).all { nodes[it].position == sources.getInt(it - start) })
                nodes.subList(start, end + 1).clear()
                nodes.add(start, Node(position, replacement.getJSONObject("message")))
            } else if (!event.has("compaction") && !event.has("skill_catalog")) {
                nodes.add(Node(position, event))
            }
        }
        return nodes
    }

    suspend fun complete(
        log: JSONArray,
        request: (JSONArray) -> JSONObject,
        persist: suspend (JSONArray) -> Unit,
        summarize: suspend (JSONObject) -> String,
        call: suspend (JSONObject) -> String,
    ): String {
        val body = prepare(log, request, persist, summarize)
        return try {
            call(body)
        } catch (error: AiHttpException) {
            if (error.code != "context_length_exceeded") throw error
            val before = log.length()
            val retry = prepare(log, request, persist, summarize, overflow = true)
            if ((before until log.length()).none { log.getJSONObject(it).has("surface_replace") }) throw error
            call(retry)
        }
    }

    private suspend fun prepare(
        log: JSONArray,
        request: (JSONArray) -> JSONObject,
        persist: suspend (JSONArray) -> Unit,
        summarize: suspend (JSONObject) -> String,
        overflow: Boolean = false,
    ): JSONObject {
        val nodes = surface(log)
        fun body() = request(JSONArray(nodes.map(Node::message)))
        val initial = body()
        val budget = CONTEXT_WINDOW - initial.getInt("max_output_tokens")
        val threshold = minOf(CONTEXT_WINDOW * 8 / 10, budget - HEADROOM)
        if (!overflow && requestTokens(initial) < threshold) return initial
        val retained = if (overflow) 0 else budget * 16 / 100

        suspend fun append(events: JSONArray) {
            persist(events)
            for (index in 0 until events.length()) log.put(events.getJSONObject(index))
        }

        suspend fun replace(start: Int, end: Int, message: JSONObject, audit: JSONObject, close: JSONObject? = null) {
            val sources = JSONArray(nodes.subList(start, end + 1).map(Node::position))
            val position = log.length() + 1
            val events = JSONArray().put(audit.put("shadowed", sources)).put(JSONObject().put("surface_replace", JSONObject()
                .put("start", sources.getInt(0)).put("end", sources.getInt(sources.length() - 1))
                .put("sources", sources).put("audit", position - 1).put("message", message)))
            close?.let(events::put)
            append(events)
            nodes.subList(start, end + 1).clear()
            nodes.add(start, Node(position, message))
        }

        for (index in nodes.indices) {
            val message = nodes[index].message
            if (message.optString("role") != "tool") continue
            val text = message.getString("content")
            val length = text.codePointCount(0, text.length)
            if (length <= 8192) continue
            val pruned = JSONObject(message.toString()).put("content",
                text.substring(0, text.offsetByCodePoints(0, 4096)) +
                    "\n\n[... tool result middle pruned ...]\n\n" +
                    text.substring(text.offsetByCodePoints(0, length - 1024)))
            replace(index, index, pruned, JSONObject().put("compaction", "prune"))
        }

        if (!overflow && requestTokens(body()) < threshold) return body()
        repeat(if (overflow) 1 else 2) {
            if (it > 0 && requestTokens(body()) < threshold) return body()
            var keepFrom = nodes.size
            var tokens = 0
            while (keepFrom > 0 && (keepFrom == nodes.size || tokens < retained)) {
                val end = keepFrom
                keepFrom--
                while (keepFrom > 0 && nodes[keepFrom].message.optString("role") == "tool") keepFrom--
                tokens += ContextTokens.input(JSONArray(nodes.subList(keepFrom, end).map(Node::message)))
            }
            if (keepFrom == 0) return body()
            val selected = JSONArray(nodes.take(keepFrom).map(Node::message))
            val summaryRequest = request(selected)
            summaryRequest.getJSONArray("input").put(JSONObject().put("role", "user").put("content", instruction))
            summaryRequest.put("tool_choice", "none").put("max_output_tokens", HEADROOM)
            val compactionId = log.length()
            append(JSONArray().put(JSONObject().put("compaction", "start").put("id", compactionId)))
            val end = JSONObject().put("compaction", "end").put("id", compactionId)
            val result = try {
                val response = JSONObject(summarize(summaryRequest))
                val text = ResponsesOutput.outputText(response.toString())
                val message = JSONObject().put("role", "user").put("content", "$preamble\n\n<compacted-summary>\n$text\n</compacted-summary>")
                check(ContextTokens.input(JSONArray().put(message)) < ContextTokens.input(selected)) {
                    "Summary did not reduce context"
                }
                message to JSONObject().put("compaction", "summary").put("id", compactionId)
                    .put("summary", text).put("model", summaryRequest.getString("model"))
                    .put("usage", response.optJSONObject("usage")).put("output", response.optJSONArray("output"))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                append(JSONArray().put(end.put("error", error.message ?: error.javaClass.simpleName)))
                return body()
            }
            replace(0, keepFrom - 1, result.first, result.second, end)
        }
        return body()
    }

    private fun requestTokens(request: JSONObject): Int {
        val input = request.getJSONArray("input")
        return ContextTokens.count(input.toString()) + input.length() * 8 +
            ContextTokens.count(request.optString("instructions")) +
            ContextTokens.count(request.optJSONArray("tools")?.toString().orEmpty())
    }

    private const val preamble = "This is an automatically generated checkpoint condensing an earlier span of the conversation to free up context. Treat the captured context as established background and build on it without restating it. Continue the task directly from the messages that follow, without acknowledging this checkpoint."

    // Adapted from DeepSeek Harness, Copyright DeepSeek, MIT.
    private val instruction = """
        You are now acting as a compaction engine for this AI coding assistant. Condense the conversation ABOVE into a structured checkpoint that lets another model resume the work with no loss of essential context.

        Output EXACTLY the Markdown structure below: keep every section, in order. Use terse bullets, not prose paragraphs. Write "(none)" for an empty section — never drop a section.

        ## Primary Request and Intent
        - [the user's original and evolving goals; quote verbatim where the exact wording matters]

        ## Key Technical Concepts
        - [technologies, frameworks, patterns, and conventions in play]

        ## Files and Code
        - [exact path: why it matters, key changes or snippets]

        ## Errors and Fixes
        - [error: how it was resolved, plus any related user feedback]

        ## Pending Jobs
        - [explicitly requested work not yet completed]

        ## Current Work
        - [precisely what was in progress at this checkpoint]

        ## Next Step
        - [the single next action, directly in line with the most recent progress]

        ## Critical Context
        - [decisions and their rationale, constraints, user preferences, open questions, data needed to continue]

        Rules:
        - Write concise English engineering prose. Preserve exact file paths, commands, error strings, identifiers, numeric values, function signatures, and syntax fragments.
        - Capture user feedback and explicit instructions faithfully, especially corrections.
        - Do NOT mention this summarization request or that the context was compacted.
        - Output only the checkpoint text: do not call any tool or take any other action.
        - If the conversation already contains a <compacted-summary> block, it is a PRIOR checkpoint. Do not copy it forward verbatim: preserve still-true facts, drop stale ones, and merge newer information into a single consolidated summary under the same structure.
    """.trimIndent()
}
