package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.agent.TaskCheckpoint
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object DailyJournal {
    suspend fun finishDueDays(context: Context, checkConfig: suspend () -> Unit, now: ZonedDateTime,
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null): Boolean =
        drainMemoryBatches { finishDay(context,checkConfig,now,generate) }

    suspend fun finishDay(context: Context, checkConfig: suspend () -> Unit,
        now: ZonedDateTime = ZonedDateTime.now(),
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null): Boolean {
        val today = MemoryDay(now.toLocalDate(), now.zone)
        val until = if (now < today.summaryTime) today.start else today.end
        val day = SessionStore.read(context) { db ->
            db.rawQuery("SELECT occurred_at FROM journal_dirty WHERE occurred_at<? ORDER BY occurred_at LIMIT 1",
                arrayOf(until.toString())).use {
                if (!it.moveToFirst()) null else MemoryDay(java.time.Instant.ofEpochMilli(it.getLong(0))
                    .atZone(now.zone).toLocalDate(),now.zone)
            }
        } ?: return true
        val boundary = day.summaryTime.toInstant().toEpochMilli()
        val job = "day/${day.start}"
        val blocks = SessionStore.readSnapshot(context) { db ->
            if (!JournalWork.ready(db,job)) return@readSnapshot null
            val pending = db.rawQuery("SELECT 1 FROM journal_pending WHERE started_at<? LIMIT 1",
                arrayOf(boundary.toString())).use { it.moveToFirst() }
            if (pending) return@readSnapshot null
            JournalStore.blocks(db,day.start,boundary,ascending=true,limit=Int.MAX_VALUE)
        } ?: return true
        if (blocks.isEmpty()) {
            SessionStore.locked(context) { db ->
                db.execSQL("""DELETE FROM journal_dirty WHERE occurred_at>=? AND occurred_at<?
                    AND NOT EXISTS(SELECT 1 FROM block WHERE occurred_at>=? AND occurred_at<?)""",
                    arrayOf(day.start,day.end,day.start,boundary))
            }
            return false
        }
        val checkpoint = TaskCheckpoint(context)
        val summary = try {
            generate?.invoke(context,blocks) ?: summarize(context,blocks,day,checkpoint,checkConfig)
        } catch (error: Exception) {
            if (!error.canReduceMemoryBatch()) throw error
            SessionStore.locked(context) { db -> JournalWork.defer(db,job,System.currentTimeMillis()) }
            return true
        }
        checkConfig()
        if (!JournalStore.summary(context,day,blocks,summary)) return true
        checkpoint.clear()
        return false
    }

    private val paragraphBreak = Regex("""\r?\n\s*\r?\n""")

    internal fun summaryTool(minBodyParagraphs: Int = 0) = JournalSkills.result("summarize_journal",
        "提交一篇覆盖当天主要经历的个人日记，篇幅与实际内容相称。",
        AppPrompts.Journal.summary,
        JsonSchema.obj(
            "title" to JsonSchema.string().put("description", "从具体场景或变化中取一个简短题目，支持行内 Markdown"),
            "abstract" to JsonSchema.string().put("description", "日记开头的一两句话，支持行内 Markdown，也用作首页预览"),
            "body" to JsonSchema.string().put("description", "接续开头展开主要经历和具体进展，用空行分隔自然段"),
        )) {
        val summary = DailySummary.fromFields(it.getString("title"), it.getString("abstract"), it.getString("body"))
        require(summary.title.isNotBlank() && summary.abstract.isNotBlank()) { "题目和日记开头不能为空" }
        val markdown = summary.markdown()
        require(markdown.length <= 4000) { "请将日记精简至 4000 字符内" }
        if (minBodyParagraphs > 0) {
            val paragraphs = summary.body.split(paragraphBreak).map { paragraph ->
                paragraph.lineSequence().filterNot { it.trimStart().startsWith("#") }.joinToString("\n").trim()
            }.filter { it.isNotEmpty() && it != summary.abstract }.distinct()
            require(paragraphs.size >= minBodyParagraphs) {
                "body 请重新核对全部材料，补写遗漏的主要经历和具体进展。至少写 $minBodyParagraphs 个内容不同的正文段落，用空行分隔，不重复开头。"
            }
        }
        markdown
    }

    private const val compactDescriptionLength = 240

    private fun excerpt(text: String, limit: Int = compactDescriptionLength): String {
        if (text.length <= limit) return text
        val half = limit / 2
        return text.take(half).dropLastWhile { it.isHighSurrogate() } + "…" +
            text.takeLast(limit - half - 1).dropWhile { it.isLowSurrogate() }
    }

    private fun eventRows(blocks: List<JournalBlock>, fields: (JournalBlock) -> JSONObject): List<JSONObject> {
        val ids = blocks.mapTo(hashSetOf()) { it.id }
        val children = blocks.groupBy { it.parent }
        fun entry(block: JournalBlock): JSONObject {
            val record = fields(block)
            children[block.id]?.let { record.put("topics", JSONArray(it.map(::entry))) }
            return record
        }
        return blocks.filter { it.parent !in ids }.map(::entry)
    }

    private fun summaryRows(blocks: List<JournalBlock>, compact: Boolean) = eventRows(blocks) { block ->
        val description = if (compact) excerpt(block.body) else block.body
        val title = if (compact) excerpt(block.title) else block.title
        JSONObject().put("title", title).put("description", description)
    }

    private fun summaryEntry(row: JSONObject): JSONArray {
        val entry = JSONArray().put(row.getString("title")).put(row.getString("description"))
        row.optJSONArray("topics")?.let { topics ->
            entry.put(JSONArray(List(topics.length()) { summaryEntry(topics.getJSONObject(it)) }))
        }
        return entry
    }

    private fun minimumBodyParagraphs(rows: List<JSONObject>): Int {
        val events = rows.filter { it.getString("description").isNotBlank() }
            .distinctBy { it.getString("title") }.distinctBy { it.getString("description") }
        return if (events.size >= 4 && events.sumOf { it.getString("description").length } >= 240) 2 else 0
    }

    private fun splitSummary(rows: List<JSONObject>): Pair<List<JSONObject>, List<JSONObject>>? {
        if (rows.size > 1) {
            val mid = rows.size / 2
            return rows.take(mid) to rows.drop(mid)
        }
        val parent = rows.singleOrNull() ?: return null
        val topics = parent.optJSONArray("topics") ?: return null
        val (left, right) = splitSummary(List(topics.length(), topics::getJSONObject)) ?: return null
        fun part(children: List<JSONObject>) = listOf(JSONObject()
            .put("title", parent.getString("title")).put("description", parent.getString("description"))
            .put("topics", JSONArray(children)))
        return part(left) to part(right)
    }

    internal suspend fun writeSummary(day: MemoryDay, blocks: List<JournalBlock>,
        write: suspend (JSONArray, StructuredResultTool<String>) -> String): String {
        suspend fun submit(field: String, values: List<*>, minimum: Int): String {
            val payload = JSONObject().put("date", day.date.toString())
            if (minimum > 0) payload.put("min_body_paragraphs", minimum)
            payload.put(field, JSONArray(values))
            return write(journalInput(payload), summaryTool(minimum))
        }
        suspend fun merge(drafts: List<String>, minimum: Int): String {
            val smaller = listOf(1000, compactDescriptionLength).map { limit -> drafts.map { excerpt(it, limit) } }
            val attempts = (listOf(drafts) + smaller).distinct()
            for (parts in attempts.dropLast(1)) {
                try {
                    return submit("partial_summaries", parts, minimum)
                } catch (error: Exception) {
                    if (!error.isMemorySizeLimit()) throw error
                }
            }
            return submit("partial_summaries", attempts.last(), minimum)
        }
        suspend fun reduce(rows: List<JSONObject>): String {
            val minimum = minimumBodyParagraphs(rows)
            val entries = rows.map(::summaryEntry)
            try {
                return submit("journal", entries, minimum)
            } catch (error: Exception) {
                if (!error.isMemorySizeLimit()) throw error
                val (left,right) = splitSummary(rows) ?: throw error
                // An output ceiling on a small input does not justify one model call
                // per record. Reuse the complete notes as local drafts, without truncation.
                if (error is com.locusable.admh.ai.OutputLimitException &&
                    entries.sumOf { it.toString().length } <= 12_000) {
                    val drafts = listOf(left,right).map { part ->
                        part.joinToString("\n") { summaryEntry(it).toString() }
                    }
                    try {
                        return submit("partial_summaries",drafts,minimum)
                    } catch (fallback: Exception) {
                        // Repeated output failure leaves the whole day pending. Only an
                        // actual input-size error warrants further splitting here.
                        if (!fallback.isMemorySizeLimit() || fallback is com.locusable.admh.ai.OutputLimitException)
                            throw fallback
                    }
                }
                return merge(listOf(reduce(left),reduce(right)),minimum)
            }
        }
        val canCompact = blocks.any { maxOf(it.title.length, it.body.length) > compactDescriptionLength }
        if (canCompact) {
            try {
                val rows = summaryRows(blocks, compact = false)
                return submit("journal", rows.map(::summaryEntry), minimumBodyParagraphs(rows))
            } catch (error: Exception) {
                if (!error.isMemorySizeLimit()) throw error
            }
        }
        return reduce(summaryRows(blocks, compact = canCompact))
    }

    private suspend fun summarize(context: Context, blocks: List<JournalBlock>, day: MemoryDay,
        checkpoint: TaskCheckpoint, checkConfig: suspend () -> Unit): String = withContext(Dispatchers.IO) {
        check(AiSettings.ready(context))
        val config = AiSettings.load(context)
        suspend fun write(payload: JSONArray, tool: StructuredResultTool<String>): String {
            checkConfig()
            return checkpoint.run(config, payload, tool) { checked ->
                runTaskAgent(config, payload, checked, background=true)
            }
        }
        writeSummary(day, blocks, ::write)
    }
}
