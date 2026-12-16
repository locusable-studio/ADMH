package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.domain.memory.DailySummary
import com.locusable.admh.appText
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object JournalAgent {
    private fun input(vararg parts: JSONObject) = JSONArray(parts.map {
        JSONObject().put("role", "user").put("content", it.toString())
    })
    private fun strings() = JsonSchema.array(JsonSchema.string())
    private fun JSONArray.ids() = List(length()) { getString(it) }.toSet()

    internal fun parse(json: JSONObject, rows: List<MemorySegment>, pages: List<JournalPage>): List<EntryDraft> {
        val allowed = pages.map { it.id }.toSet()
        val sources = rows.associateBy { it.id }
        val blocks = json.getJSONArray("blocks")
        require(blocks.length() <= 60)
        return buildList<EntryDraft> {
            for (i in 0 until blocks.length()) {
                val b = blocks.getJSONObject(i)
                val draft = EntryDraft(b.getString("title").trim(),b.getString("body").trim(),b.getString("kind"),
                    b.getJSONArray("pages").ids(),b.getJSONArray("sources").ids(),b.getInt("parent"),
                    b.optString("value").trim(),b.optString("unit").trim(),
                    newPages = b.optJSONArray("new_pages")?.ids().orEmpty())
                require(draft.title.length in 1..300 && draft.body.length <= 4000 && draft.kind in journalKinds)
                require(draft.parentIndex in -1 until i && draft.validDetails())
                require(draft.sources.isNotEmpty() && sources.keys.containsAll(draft.sources) && allowed.containsAll(draft.pages))
                val commitment = b.optString("self_commitment").trim()
                val unsupportedTask = draft.kind == "todo" && (commitment.isBlank() || draft.sources.none { id ->
                    val source = sources.getValue(id)
                    source.speakerIsSelf && source.speaker.status == "matched" && source.text.contains(commitment)
                })
                add(if (unsupportedTask) draft.copy(kind = "note") else draft)
            }
        }
    }

    suspend fun organize(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): Boolean {
        val pending = SessionStore.read(context) { JournalStore.pending(it,cutoff,60) }
        if (pending.isEmpty()) return true
        processSummaryPrefix(pending.size) { size ->
            val rows = pending.take(size)
            val transcript = rows.joinToString(" ") { it.text }
            val terms = com.locusable.admh.data.ContentIndex.terms(transcript)
            val (direct,others) = SessionStore.read(context) { JournalStore.pages(it, includeUnlinked = true) }
                .partition { transcript.contains(it.name,true) }
            val pages = direct + others.sortedByDescending { page ->
                com.locusable.admh.data.ContentIndex.terms(page.name+" "+page.description)
                    .sumOf { if (it in terms) it.length else 0 }
            }.take((50-direct.size).coerceAtLeast(0))
            // Select by relevance first. Recency and transcript mentions must not reorder an unchanged catalog.
            val catalog = JSONObject()
                .put("preferences", ConversationMemory.read(context).text)
                .put("pages", JSONArray(pages.sortedBy { it.id }.map {
                    JSONObject().put("id", it.id).put("name", it.name).put("description", it.description.take(160))
                }))
            val zone = java.time.ZoneId.systemDefault()
            val batch = JSONObject().put("segments", JSONArray(rows.map {
                it.json().put("local_time",java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toString())
            }))
            val schema = JsonSchema.obj("blocks" to JsonSchema.array(JsonSchema.obj(
                "title" to JsonSchema.string(),"body" to JsonSchema.string(),"kind" to JsonSchema.string(*journalKinds.toTypedArray()),
                "self_commitment" to JsonSchema.string(), "parent" to JSONObject().put("type","integer"),"pages" to strings(),"new_pages" to strings(),"sources" to strings(),
                "value" to JsonSchema.string(),"unit" to JsonSchema.string(),
                required=listOf("title","body","kind","parent","pages","sources"))))
            val tool = StructuredResultTool("organize_journal","提交按事件整理的日记记录、来源和页面关联。只提交值得回顾或跟进的内容，整批无记录价值时提交空的 blocks 数组。",AppPrompts.Journal.organize,schema) { parse(it,rows,pages) }
            val result=runTaskAgent(config,input(catalog, batch),tool,request=request)
            checkConfig()
            JournalStore.commit(context,rows,result)
        }
        return false
    }

    suspend fun finishDay(context: Context, checkConfig: suspend () -> Unit,
        now: ZonedDateTime = ZonedDateTime.now(),
        generate: suspend (Context, List<JournalBlock>) -> String = ::summarize): Boolean {
        val today = MemoryDay(now.toLocalDate(), now.zone)
        val until = if (now < today.summaryTime) today.start else today.end
        val day = SessionStore.read(context) { db ->
            db.rawQuery("SELECT occurred_at FROM journal_dirty WHERE occurred_at<? ORDER BY occurred_at LIMIT 1",
                arrayOf(until.toString())).use {
                if (!it.moveToFirst()) null else MemoryDay(java.time.Instant.ofEpochMilli(it.getLong(0))
                    .atZone(now.zone).toLocalDate(),now.zone)
            }
        } ?: return true
        val blocks = SessionStore.read(context) { JournalStore.blocks(it,day.start,day.end,ascending=true,limit=Int.MAX_VALUE) }
        if (blocks.isEmpty()) {
            SessionStore.locked(context) { db ->
                db.execSQL("""DELETE FROM journal_dirty WHERE occurred_at>=? AND occurred_at<?
                    AND NOT EXISTS(SELECT 1 FROM block WHERE occurred_at>=? AND occurred_at<?)""",
                    arrayOf(day.start,day.end,day.start,day.end))
            }
            return false
        }
        val summary = generate(context,blocks)
        checkConfig()
        JournalStore.summary(context,day,blocks,summary)
        return false
    }

    internal fun summaryTool() = StructuredResultTool("summarize_journal",
        "提交一篇当日回顾，分别提供标题、摘要和补充正文。",
        AppPrompts.Journal.summary,
        JsonSchema.obj("title" to JsonSchema.string(), "abstract" to JsonSchema.string(), "body" to JsonSchema.string())) {
        val summary = DailySummary.fromFields(it.getString("title"), it.getString("abstract"), it.getString("body"))
        require(summary.title.isNotBlank() && summary.abstract.isNotBlank()) { "标题和摘要不能为空" }
        summary.markdown().also { text -> require(text.length <= 4000) { "请将回顾精简至 4000 字符内" } }
    }

    private suspend fun summarize(context: Context, blocks: List<JournalBlock>): String = withContext(Dispatchers.IO) {
        check(AiSettings.ready(context))
        val tool = summaryTool()
        val config = AiSettings.load(context)
        var texts = blocks.map { "${it.title} ${it.value} ${it.unit} ${it.body} ${if (it.kind == "todo") "done="+it.done else ""}" }
        require(texts.isNotEmpty())
        do {
            val chunks = mutableListOf<String>()
            val part = StringBuilder()
            for (text in texts) {
                if (part.length + text.length > 16000 && part.isNotEmpty()) {
                    chunks.add(part.toString())
                    part.clear()
                }
                part.appendLine(text)
            }
            chunks.add(part.toString())
            texts = chunks.map {
                runTaskAgent(config,input(JSONObject().put("journal",it)),tool)
            }
        } while (texts.size > 1)
        texts.single()
    }

    data class Answer(val text: String, val links: List<String>, val proposal: String,
        val target: JournalBlock?, val choices: List<String>, val changes: List<JournalChange>)

    suspend fun ask(context: Context, question: String, config: AiConfig,
        preview: (String) -> Unit = {},
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = { settings, profile, body ->
            preview("")
            val stream = JournalAnswerStream(preview)
            ResponsesClient.requestToolStream(settings, profile, body) { name, delta ->
                if (name == "answer_journal") stream.append(delta)
            }
        },
        progress: (String) -> Unit): Answer = withContext(Dispatchers.IO) {
        val read = mutableMapOf<String,JournalBlock>()
        val schema = JsonSchema.obj("answer" to JsonSchema.string(),"links" to strings(),"proposal" to JsonSchema.string(),
            "edit_id" to JsonSchema.string(),"choices" to strings(),required=listOf("answer","links","proposal"))
        val destructive = com.locusable.admh.data.settings.JournalPermissions.destructive(context)
        if (destructive) schema.getJSONObject("properties").put("changes",JsonSchema.array(JsonSchema.obj(
            "id" to JsonSchema.string(),"action" to JsonSchema.string("delete","rename"),"title" to JsonSchema.string())))
        val tool = StructuredResultTool("answer_journal","提交回答和相关记录。用户明确要求新增的笔记直接保存，修改或删除已有记录须确认。",AppPrompts.Journal.answer(destructive),schema) {
            val links = it.getJSONArray("links").ids()
            require(read.keys.containsAll(links) && it.getString("answer").isNotBlank())
            val target = it.optString("edit_id").takeIf(String::isNotBlank)?.let { id -> requireNotNull(read[id]) }
            val proposal = it.getString("proposal").trim()
            val choices = it.optJSONArray("choices")?.ids().orEmpty().filter { choice -> choice.length in 1..100 }.take(4)
            require(proposal.length<=4000 && (target==null || proposal.isNotEmpty()))
            require(choices.isEmpty() || proposal.isEmpty())
            val edits=it.optJSONArray("changes") ?: JSONArray()
            require(edits.length()==0 || (destructive && proposal.isEmpty() && choices.isEmpty()))
            val changes=List(edits.length()) { i ->
                val edit=edits.getJSONObject(i)
                val original=requireNotNull(read[edit.getString("id")])
                val title=edit.getString("title").trim()
                val delete=edit.getString("action")=="delete"
                require(if (delete) title.isEmpty() else title.length in 1..4000)
                JournalChange(original,if(delete) null else title)
            }
            require(changes.distinctBy { change -> change.original.id }.size==changes.size)
            Answer(it.getString("answer"),links.toList(),proposal,target,choices,changes)
        }
        val recent = SessionStore.read(context) { JournalStore.messages(it,limit=11) }
        val current = recent.firstOrNull()?.takeIf { it.user && it.text == question }
        val history = recent.drop(if (current == null) 0 else 1).take(10)
        val now = current?.let { java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()) } ?: ZonedDateTime.now()
        val time = ConversationTime(now)
        val conversation = history.asReversed().chunked(2).map { pair ->
            JSONObject().put("history", JSONArray(pair.map {
                JSONObject().put("role", if (it.user) "user" else "assistant").put("text", it.text.take(1200)).put("message_id",it.id).put("time",time.local(it.at))
            }))
        } + JSONObject().put("question", question).put("now", now.toString())
        fun keyword() = JsonSchema.string().put("maxLength", 300)
            .put("description", "原文中可能出现的短关键词。浏览列表时省略，不填问题整句。")
        fun offset() = JSONObject().put("type", "integer").put("minimum", 0).put("maximum", 100_000)
        val pages = ToolDefinition(JsonSchema.obj("query" to keyword(), "offset" to offset(), required = emptyList()),
            "列出有日记关联的页面或按名称、描述查找。每次最多 10 个，按 next_offset 翻页。") { args ->
            val query = args.optString("query").trim()
            val start = args.optInt("offset", 0)
            progress(appText(R.string.j_find_pages, query.ifEmpty { appText(R.string.j_pages) }))
            val matches = SessionStore.read(context) { db ->
                JournalStore.pages(db).filter { it.name.contains(query, true) || it.description.contains(query, true) }
            }
            val batch = matches.drop(start).take(10)
            JSONObject().put("total", matches.size).put("has_more", start + batch.size < matches.size)
                .put("next_offset", start + batch.size).put("pages", JSONArray(batch.map {
                    JSONObject().put("page_id", it.id).put("name", it.name).put("description", it.description.take(600))
                        .put("entry_count", it.count)
                }))
        }
        val search = ToolDefinition(time.schema(JsonSchema.obj(
            "query" to keyword(), "offset" to offset(),
            "page_id" to JsonSchema.string().put("description", "search_pages 返回的 page_id，仅查该页面关联的日记。"),
            required = emptyList())),
            "查日记。无参数时返回最近记录。日期、页面和关键词可组合。每次最多 10 条，按 next_offset 翻页。") { args ->
            val q = args.optString("query").trim()
            val start = args.optInt("offset", 0)
            val page = args.optString("page_id").trim().ifEmpty { null }
            val range = time.bounds(args)
            val label = listOf(args.optString("date"),args.optString("end_date"),q).filter(String::isNotBlank).joinToString(" · ")
            progress(appText(R.string.j_find_journal, label.ifBlank { appText(if (page == null) R.string.j_recent_records else R.string.j_related) }))
            val (rows, sourceIds) = SessionStore.readSnapshot(context) { db ->
                val matches = JournalStore.blocks(db, start = range.first, end = range.second, page = page, query = q, limit = 11, offset = start)
                matches to matches.take(10).associate { it.id to JournalStore.sourceIds(db,it.id) }
            }
            JSONObject().put("query_range",time.describe(range)).put("has_more",rows.size>10).put("next_offset",start+minOf(rows.size,10)).put("blocks",JSONArray(rows.take(10).map {
                read[it.id]=it
                JSONObject().put("id",it.id).put("title",it.title).put("body",it.body.take(1500))
                    .put("source_ids",JSONArray(sourceIds.getValue(it.id)))
                    .put("value",it.value).put("unit",it.unit).put("kind",it.kind).put("done",it.done)
                    .put("time",java.time.Instant.ofEpochMilli(it.at).atZone(now.zone).toOffsetDateTime().toString())
            }))
        }
        val semantic = ToolDefinition(time.schema(JsonSchema.obj("query" to JsonSchema.string().put("maxLength",300).put("minLength",1))),
            "用自然语言找语义相关的转写片段，最多返回 8 条候选。相似度不能证明说话人身份。") { args ->
            val q = args.getString("query")
            progress(appText(R.string.j_find_semantic, q))
            val range = time.bounds(args)
            val matches = MemoryVectors.search(context,q,range.first,range.second,limit=8)
            JSONObject().put("query_range", time.describe(range)).put("matches",JSONArray(matches.map { it.json(false).put("time",time.local(it.startedAt)) }))
        }
        runTaskAgent(config,input(*conversation.toTypedArray()),tool,request=request,maxRequests=8,
            tools=processingTools(context,time,progress) + conversationTools(context,time,read,progress) +
                ("search_journal" to search)+("search_pages" to pages)+("semantic_sources" to semantic))
    }
}
