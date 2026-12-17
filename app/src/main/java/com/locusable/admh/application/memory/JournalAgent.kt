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
import com.locusable.admh.application.agent.TaskCheckpoint
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import java.time.ZonedDateTime
import java.util.Locale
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

    internal fun parse(json: JSONObject, rows: List<MemorySegment>, pages: List<JournalPage>,
        existing: Map<String,JournalBlock> = emptyMap()): List<EntryDraft> {
        val merged = hashSetOf<String>()
        fun target(id: String): JournalBlock? {
            if (id.isBlank()) return null
            return requireNotNull(existing[id]?.takeIf { it.kind == "note" }) { "只能使用 existing_blocks 中的 note ID" }
        }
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
                    newPages = b.optJSONArray("new_pages")?.ids().orEmpty(),
                    existingRoot = target(b.optString("continue_root")),
                    mergeInto = target(b.optString("merge_into")))
                draft.existingRoot?.let {
                    require(it.parent == null && draft.parentIndex == -1 && draft.mergeInto == null) {
                        "continue_root 只能指向根记录，parent 填 -1，不能同时使用 merge_into"
                    }
                }
                draft.mergeInto?.let {
                    require(merged.add(it.id)) { "同一 note 只能合并一次" }
                    draft.forCommit()
                }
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

    private fun normalizedName(name: String) = name.trim().lowercase(Locale.ROOT)

    internal fun parsePageDescriptions(
        json: JSONObject, sources: List<MemorySegment>, drafts: List<EntryDraft>, pages: List<JournalPage>,
    ): Map<String, String> {
        val byId = pages.associateBy { it.id }
        val sourceById = sources.associateBy { it.id }
        val aliasOwners = pages.flatMap { page ->
            page.aliases.map { normalizedName(it) to page.name }
        }.toMap()
        fun canonicalName(name: String): String = aliasOwners[normalizedName(name)] ?: name
        val referenced = drafts.flatMap { it.pages }.toSet()
        require(referenced.all { it in byId }) { "page_descriptions 引用了不在页面目录中的页面" }
        val existing = referenced.map { byId.getValue(it).name }

        val declaredNew = buildList {
            for (draft in drafts) for (candidate in draft.newPages) {
                val name = candidate.trim()
                if (name.length in 1..80 && name.none { it == '[' || it == ']' || it.isISOControl() }) add(canonicalName(name))
            }
        }.distinctBy(::normalizedName)
        val acceptedNew = buildList {
            for (draft in drafts) {
                val evidence = draft.sources.mapNotNull { sourceById[it] }
                for (candidate in draft.newPages) {
                    val name = candidate.trim()
                    if (name.length in 1..80 && name.none { it == '[' || it == ']' || it.isISOControl() } &&
                        evidence.any { it.text.contains(name, ignoreCase = true) }) add(canonicalName(name))
                }
            }
        }.distinctBy(::normalizedName)

        val canonical = linkedMapOf<String, String>()
        existing.forEach { canonical.putIfAbsent(normalizedName(it), it) }
        declaredNew.forEach { canonical.putIfAbsent(normalizedName(it), it) }
        val wanted = linkedMapOf<String, String>()
        existing.forEach { wanted[normalizedName(it)] = it }
        acceptedNew.forEach { wanted.putIfAbsent(normalizedName(it), it) }

        val descriptions = linkedMapOf<String, String>()
        val array = json.optJSONArray("page_descriptions") ?: JSONArray()
        for (index in 0 until array.length()) {
            val entry = array.getJSONObject(index)
            val id = entry.optString("id").trim()
            val name = entry.optString("name").trim()
            val description = entry.optString("description").trim()
            require(description.length in 1..200) {
                "page_descriptions[$index].description 必须为 1–200 字的页面描述"
            }
            val key = if (id.isNotEmpty()) {
                val page = byId[id] ?: throw IllegalArgumentException("page_descriptions[$index].id 不是已知页面")
                val key = normalizedName(page.name)
                require(key in wanted) { "page_descriptions 只能写本次 blocks 引用或新建的页面" }
                require(normalizedName(canonicalName(name)) == key) { "page_descriptions[$index].name 与页面 ID 对应的名称不一致" }
                key
            } else {
                val key = normalizedName(canonicalName(name))
                require(key in canonical) { "page_descriptions[$index].name 不是本次涉及或 new_pages 声明的页面名称" }
                key
            }
            require(descriptions.put(key, description) == null) { "同一页面在 page_descriptions 中只能出现一次" }
        }
        val missing = wanted.filterKeys { it !in descriptions }.values
        require(missing.isEmpty()) { "page_descriptions 缺少本次涉及页面的描述：${missing.joinToString("、")}" }
        return descriptions.entries.associate { (key, description) -> canonical.getValue(key) to description }
    }

    suspend fun organize(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): Boolean {
        val pending = SessionStore.read(context) { JournalStore.pending(it,cutoff,60) }
        if (pending.isEmpty()) return true
        if (com.locusable.admh.speaker.MemorySpeakerJobs.awaitingMatches(context, pending)) throw SpeakerBatchPending()
        val zone = java.time.ZoneId.systemDefault()
        val firstAt = pending.first().startedAt
        val day = MemoryDay(java.time.Instant.ofEpochMilli(firstAt).atZone(zone).toLocalDate(), zone)
        val recorded = SessionStore.read(context) { db ->
            JournalStore.blocks(db,day.start,firstAt + 1,limit=Int.MAX_VALUE,recordedOnly=true)
        }
        processSummaryPrefix(pending.size) { size ->
            val rows = pending.take(size)
            val transcript = rows.joinToString(" ") { it.text }
            val terms = com.locusable.admh.data.ContentIndex.terms(transcript)
            val (direct,others) = SessionStore.read(context) { JournalStore.pages(it, includeUnlinked = true) }
                .partition { page ->
                    (listOf(page.name) + page.aliases).any { transcript.contains(it, true) }
                }
            val pages = direct + others.sortedByDescending { page ->
                com.locusable.admh.data.ContentIndex.terms(
                    (listOf(page.name) + page.aliases + page.description).joinToString(" ")
                )
                    .sumOf { if (it in terms) it.length else 0 }
            }.take((50-direct.size).coerceAtLeast(0))
            // Select by relevance first. Recency and transcript mentions must not reorder an unchanged catalog.
            val byId = recorded.associateBy { it.id }
            val existing = linkedMapOf<String, JournalBlock>()
            val related = recorded.sortedByDescending { block ->
                com.locusable.admh.data.ContentIndex.terms(block.title + " " + block.body.takeLast(240))
                    .count { it in terms } + block.pages.count { id -> direct.any { it.id == id } } * 3
            }
            val budget = if (size == pending.size) 64 else 24
            for (block in recorded.take(budget / 2) + related.take(budget / 2)) {
                var current: JournalBlock? = block
                while (current != null && current.id !in existing) {
                    existing[current.id] = current
                    current = byId[current.parent]
                }
            }
            val (evidence, lastAt) = SessionStore.readSnapshot(context) { db ->
                val ids = existing.mapValues { JournalStore.sourceIds(db, it.key) }
                ids to ids.mapValues { (_, list) -> list.lastOrNull()?.let { MemoryStore.read(db,it)?.endedAt } }
            }
            val contextReplies = SessionStore.read(context) { db ->
                db.rawQuery("""SELECT id, session_id, started_at FROM ambient_memory
                    WHERE low_info=1 AND started_at BETWEEN ? AND ? AND ended_at<=? ORDER BY started_at,id""",
                    arrayOf(maxOf(day.start, firstAt-15000).toString(),
                        minOf(day.end-1,rows.last().endedAt+15000).toString(),cutoff.toString())).use { cursor ->
                    buildList {
                        while (this.size < 40 && cursor.moveToNext()) {
                            val at = cursor.getLong(2)
                            if (rows.any { it.sessionId == cursor.getString(1) && at in it.startedAt-15000..it.endedAt+15000 }) {
                                MemoryStore.read(db,cursor.getString(0))?.let { add(it) }
                            }
                        }
                    }
                }
            }
            val catalog = JSONObject()
                .put("preferences", ConversationMemory.read(context).text)
                .put("pages", JSONArray(pages.sortedBy { it.id }.map {
                    JSONObject().put("id", it.id).put("name", it.name).put("description", it.description.take(160))
                        .put("aliases", JSONArray(it.aliases))
                }))
            val batch = JSONObject().put("existing_blocks", JSONArray(existing.values.map {
                JSONObject().put("id",it.id).put("parent_id",it.parent ?: JSONObject.NULL)
                    .put("kind",it.kind).put("title",it.title).put("body",it.body.takeLast(320))
                    .put("page_ids",JSONArray(it.pages)).put("revision",it.revision)
                    .put("source_ids",JSONArray(evidence.getValue(it.id).takeLast(4)))
                    .put("last_at",lastAt[it.id]?.let { at -> java.time.Instant.ofEpochMilli(at).atZone(zone).toString() })
                    .put("local_time",java.time.Instant.ofEpochMilli(it.at).atZone(zone).toString())
            })).put("context_replies", JSONArray(contextReplies.map { it.json(false) }))
                .put("segments", JSONArray(rows.map {
                it.json().put("local_time",java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toString())
            }))
            val schema = JsonSchema.obj(
                "blocks" to JsonSchema.array(JsonSchema.obj(
                    "title" to JsonSchema.string(),"body" to JsonSchema.string(),"kind" to JsonSchema.string(*journalKinds.toTypedArray()),
                    "self_commitment" to JsonSchema.string(), "parent" to JSONObject().put("type","integer"),"pages" to strings(),"new_pages" to strings(),"sources" to strings(),
                    "continue_root" to JsonSchema.string(), "merge_into" to JsonSchema.string(),
                    "value" to JsonSchema.string(),"unit" to JsonSchema.string(),
                    required=listOf("title","body","kind","parent","pages","sources"))),
                "page_descriptions" to JsonSchema.array(JsonSchema.obj(
                    "id" to JsonSchema.string(), "name" to JsonSchema.string(),
                    "description" to JsonSchema.string().put("minLength", 1).put("maxLength", 200),
                )),
            )
            var pageDescriptions = emptyMap<String,String>()
            val tool = StructuredResultTool("organize_journal","提交按事件整理的日记记录、来源和页面关联，以及本次涉及页面的最新描述。只提交值得回顾或跟进的内容，整批无记录价值时提交空的 blocks 数组和 page_descriptions 数组。",AppPrompts.Journal.organize,schema) {
                val drafts = parse(it,rows,pages,existing)
                pageDescriptions = parsePageDescriptions(it,rows,drafts,pages)
                drafts
            }
            val checkpoint = TaskCheckpoint(context)
            val payload = input(catalog, batch)
            val allowed = rows.mapTo(hashSetOf()) { it.id } + evidence.values.flatten()
            val result = checkpoint.run(config,payload,tool) { checked ->
                runTaskAgent(config,payload,checked,request=request, tools=evidenceTools(context,allowed,existing,cutoff))
            }
            checkConfig()
            JournalStore.commit(context,rows,result,pageDescriptions)
            checkpoint.clear()
        }
        return false
    }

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
        val blocks = SessionStore.readSnapshot(context) { db ->
            val pending = db.rawQuery("SELECT 1 FROM journal_pending WHERE started_at>=? AND started_at<? LIMIT 1",
                arrayOf(day.start.toString(), boundary.toString())).use { it.moveToFirst() }
            val reviewing = db.rawQuery("SELECT 1 FROM event_review WHERE first_at>=? AND first_at<? LIMIT 1",
                arrayOf(day.start.toString(), boundary.toString())).use { it.moveToFirst() }
            if (pending || (reviewing && now < day.summaryTime.plusMinutes(15))) return@readSnapshot null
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
        val summary = generate?.invoke(context,blocks) ?: summarize(context,blocks,day,checkpoint,checkConfig)
        checkConfig()
        JournalStore.summary(context,day,blocks,summary)
        checkpoint.clear()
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

    private suspend fun summarize(context: Context, blocks: List<JournalBlock>, day: MemoryDay,
        checkpoint: TaskCheckpoint, checkConfig: suspend () -> Unit): String = withContext(Dispatchers.IO) {
        check(AiSettings.ready(context))
        val tool = summaryTool()
        val config = AiSettings.load(context)
        val preferences = ConversationMemory.read(context).text
        val (names,sources) = SessionStore.readSnapshot(context) { db ->
            JournalStore.pages(db).associate { it.id to it.name } to
                blocks.associate { it.id to JournalStore.sourceIds(db,it.id) }
        }
        val records = blocks.associateBy { it.id }
        val tools = evidenceTools(context,sources.values.flatten().toSet(),records)
        val fields = blocks.map { b ->
            JSONObject().put("id",b.id).put("parent_id",b.parent ?: JSONObject.NULL)
                .put("time",java.time.Instant.ofEpochMilli(b.at).atZone(day.zone).toString())
                .put("title",b.title).put("body",b.body).put("kind",b.kind)
                .put("value",b.value).put("unit",b.unit).put("done",b.done)
                .put("pages",JSONArray(b.pages.mapNotNull(names::get)))
                .put("source_ids",JSONArray(sources.getValue(b.id).take(8))).toString()
        }
        suspend fun reduce(parts: List<String>, partial: Boolean): String {
            checkConfig()
            val payload = input(JSONObject().put("date",day.date.toString()).put("preferences",preferences)
                .put("partial_summaries",partial).put("journal",JSONArray(parts)))
            return try {
                checkpoint.run(config,payload,tool) { checked ->
                    runTaskAgent(config,payload,checked,tools=tools)
                }
            } catch (error: Exception) {
                if (!error.canReduceMemoryBatch() || parts.size < 2 || (partial && parts.size == 2)) throw error
                val mid = parts.size / 2
                reduce(listOf(reduce(parts.take(mid),partial),reduce(parts.drop(mid),partial)),true)
            }
        }
        var texts = fields
        var partial = false
        do {
            val chunks = mutableListOf<String>()
            val part = mutableListOf<String>()
            var size = 0
            for (text in texts) {
                if (size + text.length > 16000 && part.isNotEmpty()) {
                    chunks.add(reduce(part,partial))
                    part.clear()
                    size = 0
                }
                part.add(text)
                size += text.length
            }
            chunks.add(reduce(part,partial))
            texts = chunks
            partial = true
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
            if (proposal.isNotEmpty() && target == null) {
                require(directNoteRequest(question)) { "本轮没有明确新增笔记的指令，proposal 留空，必要时询问用户。" }
            }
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
                JournalStore.pages(db).filter { page ->
                    page.name.contains(query, true) || page.description.contains(query, true) ||
                        page.aliases.any { it.contains(query, true) }
                }
            }
            val batch = matches.drop(start).take(10)
            JSONObject().put("total", matches.size).put("has_more", start + batch.size < matches.size)
                .put("next_offset", start + batch.size).put("pages", JSONArray(batch.map {
                    JSONObject().put("page_id", it.id).put("name", it.name).put("description", it.description.take(600))
                        .put("aliases", JSONArray(it.aliases))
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
        runTaskAgent(config,input(*conversation.toTypedArray()),tool,request=request,maxRequests=16,scope=time::scopeKey,
            tools=processingTools(context,time,progress) + conversationTools(context,time,read,progress) +
                ("search_journal" to search)+("search_pages" to pages)+("semantic_sources" to semantic))
    }
}
