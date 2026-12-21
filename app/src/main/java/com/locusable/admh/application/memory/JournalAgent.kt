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
import com.locusable.admh.domain.memory.journalInterval
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.agent.TaskCheckpoint
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import java.time.ZonedDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object JournalAgent {
    private fun input(vararg parts: JSONObject) = JSONArray(parts.map {
        JSONObject().put("role", "user").put("content", it.toString())
    })
    private fun strings() = JsonSchema.array(JsonSchema.string())
    private fun JSONArray.ids() = List(length()) { getString(it) }.toSet()

    internal fun organizationSchema(): JSONObject {
        val topic = JsonSchema.obj(
            "title" to JsonSchema.string(), "body" to JsonSchema.string(),
            "kind" to JsonSchema.string(*journalKinds.toTypedArray()), "self_commitment" to JsonSchema.string(),
            "pages" to strings(), "new_pages" to strings(), "sources" to strings().put("minItems",1),
            "source_quote" to JsonSchema.string().put("maxLength",32)
                .put("description","可省略。如填写，须逐字摘自首条来源"),
            "people" to personNamesSchema(), "entities" to entityDecisionsSchema(),
            "merge_into" to JsonSchema.string().put("description","同一方面的补充或更正，只填已有 note 或子项的 B 编号"),
            "same_occurrence" to JSONObject().put("type","boolean"), "category_ids" to strings(),
            required = listOf("title","body","kind","pages","sources","people","category_ids"))
        val event = JsonSchema.obj(
            "continue_root" to JsonSchema.string().put("description","同一具体事项新增独立方面时，填原笔记或事件的 B 编号"),
            "topics" to JsonSchema.array(topic).put("minItems",1).put("maxItems",60)
                .put("description","同一具体事项的不同实质方面各一项。相同方面合写正文和全部直接来源。"),
            "title" to JsonSchema.string(), "body" to JsonSchema.string(),
            required = listOf("topics"))
        return JsonSchema.obj(
            "events" to JsonSchema.array(event).put("maxItems",60),
            "page_descriptions" to JsonSchema.array(JsonSchema.obj(
                "id" to JsonSchema.string(), "name" to JsonSchema.string(),
                "description" to JsonSchema.string().put("minLength", 1).put("maxLength", 200),
            )), required = listOf("events","page_descriptions"))
    }

    internal fun parse(json: JSONObject, rows: List<MemorySegment>, pages: List<JournalPage>,
        existing: Map<String,JournalBlock> = emptyMap(), categories: List<JournalCategory> = emptyList(),
        memberships: Map<String,Map<String,String>> = emptyMap(),
        childTitles: Map<String,List<String>> = existing.values.filter { it.parent != null }
            .groupBy({ it.parent!! },{ it.title })): List<EntryDraft> {
        val merged = hashSetOf<String>()
        fun target(id: String): JournalBlock? {
            if (id.isBlank()) return null
            return requireNotNull(existing[id]?.takeIf { it.kind == "note" }) { "只能使用 existing_blocks 中的 note ID" }
        }
        val allowed = pages.associateBy { it.id }
        val sources = rows.associateBy { it.id }
        val texts = rows.associate { it.id to it.text }
        fun owner(block: JournalBlock): JournalBlock =
            generateSequence(block) { existing[it.parent] }.take(existing.size).firstOrNull { it.parent == null }
                ?: throw IllegalArgumentException("已有议题缺少所属事件")
        fun topic(b: JSONObject, root: JournalBlock?): EntryDraft {
            val old = target(b.optString("merge_into"))
            val ids = b.getJSONArray("sources").ids()
            require(ids.isNotEmpty() && sources.keys.containsAll(ids)) { "每个议题只能引用本批 segments 中直接支持它的原文 ID" }
            val draft = EntryDraft(b.getString("title").trim(),b.getString("body").trim(),b.getString("kind"),
                b.getJSONArray("pages").ids(),ids,
                categories = b.categoryIds(categories),
                newPages = b.optJSONArray("new_pages")?.ids().orEmpty(),
                people = b.optJSONArray("people")?.ids().orEmpty(),
                entities = b.entityDecisions(ids,texts,allowed),
                existingRoot = if (old == null) root else null, mergeInto = old)
            if (old != null) {
                require(merged.add(old.id)) { "同一 note 只能合并一次" }
                if (draft.categories.isNotEmpty() || memberships[old.id].orEmpty().values.any { it != "excluded" }) {
                    require(b.optBoolean("same_occurrence")) { "不同时间的变化请分别建记录，仅同一次事实的补充或纠正可用 same_occurrence=true" }
                }
                draft.forCommit()
            }
            require(draft.title.length in 1..300 && draft.body.length <= 4000 && draft.kind in journalKinds)
            require(allowed.keys.containsAll(draft.pages))
            val commitment = b.optString("self_commitment").trim()
            val unsupportedTask = draft.kind == "todo" && (commitment.isBlank() || ids.none { id ->
                val source = sources.getValue(id)
                source.speakerIsSelf && source.speaker.status == "matched" && source.text.contains(commitment)
            })
            return if (unsupportedTask) draft.copy(kind = "note") else draft
        }

        // Some providers return one event per utterance even for a single named subject.
        fun combine(first: EntryDraft, next: EntryDraft): EntryDraft? {
            if (first.kind != "note" || next.kind != "note" || first.mergeInto != null || next.mergeInto != null ||
                first.categories.isNotEmpty() || next.categories.isNotEmpty() ||
                normalizedName(first.title) != normalizedName(next.title)) return null
            val shared = first.sources.any { it in next.sources }
            if (!shared) {
                val earlier = first.sources.map(sources::getValue)
                val later = next.sources.map(sources::getValue)
                val gap = later.minOf { it.startedAt } - earlier.maxOf { it.endedAt }
                if (gap !in 0..120_000L || (earlier + later).any { it.sessionId != earlier.first().sessionId } ||
                    first.pages != next.pages || first.newPages != next.newPages ||
                    first.body != next.body && (first.title.length < 4 ||
                        (earlier + later).none { it.text.contains(first.title,ignoreCase=true) })) return null
            }
            val body = listOf(first.body,next.body).filter(String::isNotBlank).distinct().joinToString("\n")
            if (body.length > 4000) return null
            return first.copy(body=body,sources=first.sources + next.sources,pages=first.pages + next.pages,
                newPages=first.newPages + next.newPages,people=first.people + next.people,
                entities=(first.entities + next.entities).distinct())
        }

        val events = json.getJSONArray("events")
        val continued = hashSetOf<String>()
        return buildList<EntryDraft> {
            var standalone = false
            for (i in 0 until events.length()) {
                val event = events.getJSONObject(i)
                val topics = event.getJSONArray("topics")
                require(topics.length() in 1..60) { "每个事件至少一项，最多 60 项" }
                val targets = (0 until topics.length()).mapNotNull { index ->
                    target(topics.getJSONObject(index).optString("merge_into"))
                }
                val roots = (targets + listOfNotNull(target(event.optString("continue_root"))))
                    .map(::owner).distinctBy { it.id }
                require(roots.size <= 1) { "不同事件的补充请分别提交" }
                val root = roots.singleOrNull()
                if (root != null) {
                    require(root.kind == "note" && continued.add(root.id)) { "同一事件的所有议题请放入同一组 topics" }
                }
                val drafts = mutableListOf<EntryDraft>()
                for (index in 0 until topics.length()) {
                    val draft = topic(topics.getJSONObject(index),root)
                    if (draft in drafts) continue
                    val same = drafts.indexOfFirst { normalizedName(it.title) == normalizedName(draft.title) }
                    val joined = if (same < 0) null else combine(drafts[same],draft)
                    if (joined == null) drafts.add(draft) else drafts[same] = joined
                }
                val single = root == null && drafts.size == 1
                if (single && standalone) {
                    val joined = combine(last(),drafts.single())
                    if (joined != null) {
                        this[lastIndex] = joined
                        continue
                    }
                }
                standalone = single
                val additions = drafts.filter { it.mergeInto == null }
                val title = event.optString("title").trim()
                val body = event.optString("body").trim()
                val known = root?.let { childTitles[it.id] ?: listOf(it.title) }.orEmpty()
                val aspects = known.mapTo(hashSetOf(),::normalizedName)
                require(additions.all { aspects.add(normalizedName(it.title)) }) {
                    "同一议题只写一条，合并其正文与来源，后续补充用 merge_into。不同议题请用能区分的标题。"
                }
                val promote = root != null && root.id !in childTitles && additions.isNotEmpty() &&
                    title.isNotEmpty() && body.isNotEmpty() && normalizedName(title) !in aspects
                val grouped = if (root == null) additions.size > 1 else promote
                require(size + drafts.size + (if (grouped) 1 else 0) <= 60) { "每批事件和子记录合计最多 60 条" }
                if (!grouped) {
                    if (root != null && root.id in childTitles && root.id !in merged && body.isNotBlank() &&
                        body !in root.body && root.body.length + 1 + body.length <= 4000 &&
                        memberships[root.id].orEmpty().values.none { it != "excluded" }) {
                        add(EntryDraft(root.title,body,mergeInto=root,sources=drafts.flatMapTo(linkedSetOf()) { it.sources }))
                    }
                    addAll(drafts)
                    continue
                }
                require(title.length in 1..300 && body.length in 1..4000) { "新事件含多个议题时，请填写事件的 title 和概括主要结论的 body" }
                val prior = listOfNotNull(root)
                val parent = size
                add(EntryDraft(title,body,priorTopics=prior,sources=drafts.flatMapTo(linkedSetOf()) { it.sources }))
                drafts.forEach { add(if (it.mergeInto == null) it.copy(parentIndex = parent,existingRoot = null) else it) }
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
        fun canonicalName(name: String): String {
            val clean = entityName(name) ?: name
            return aliasOwners[normalizedName(clean)] ?: clean
        }
        val referenced = drafts.flatMap { it.pages }.toSet()
        require(referenced.all { it in byId }) { "page_descriptions 引用了不在页面目录中的页面" }
        val existing = referenced.map { byId.getValue(it).name }

        val resolved = drafts.flatMap { it.entities }.filter { it.name.isNotBlank() }.map { canonicalName(it.name) }
        val declaredNew = drafts.flatMap { it.newPages + it.people }.mapNotNull(::entityName).map(::canonicalName) + resolved
        fun accepted(names: (EntryDraft) -> Set<String>) = drafts.flatMap { draft ->
            val handled = draft.entities.mapTo(hashSetOf()) { entityKey(it.mention) }
            groundedEntities(names(draft).filterNot { entityKey(it) in handled },draft.sources.mapNotNull { sourceById[it]?.text })
        }.map(::canonicalName).distinctBy(::normalizedName)
        val acceptedNew = accepted { it.newPages }
        val people = (accepted { it.people } + resolved).mapTo(hashSetOf(),::normalizedName)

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
                require(key in wanted || key in people) { "page_descriptions 只能写本次议题引用或新建的页面" }
                require(normalizedName(canonicalName(name)) == key) { "page_descriptions[$index].name 与页面 ID 对应的名称不一致" }
                key
            } else {
                val key = normalizedName(canonicalName(name))
                require(key in canonical) { "page_descriptions[$index].name 不是本次涉及或 new_pages 声明的页面名称" }
                key
            }
            if (key !in wanted && key !in people) continue
            require(descriptions.put(key, description) == null) { "同一页面在 page_descriptions 中只能出现一次" }
        }
        val missing = wanted.filterKeys { it !in descriptions }.values
        require(missing.isEmpty()) { "page_descriptions 缺少本次涉及页面的描述：${missing.joinToString("、")}" }
        return descriptions.entries.associate { (key, description) -> canonical.getValue(key) to description }
    }

    suspend fun organize(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): Boolean {
        val selectedAt = System.currentTimeMillis()
        val (queued,limit) = SessionStore.read(context) { db ->
            if (!JournalWork.ready(db,JournalWork.PROVIDER,selectedAt))
                return@read null
            val rows = JournalStore.pending(db,cutoff,60,selectedAt)
            val first = rows.firstOrNull() ?: return@read null
            rows to JournalWork.batchSize(db,first.id,rows.size)
        } ?: return true
        val firstAt = queued.first().startedAt
        val zone = java.time.ZoneId.systemDefault()
        val (start,end) = journalInterval(firstAt,zone)
        val available = queued.takeWhile { it.startedAt < end }
        val boundary = (1 until available.size).firstOrNull { i ->
            val previous = available[i - 1]
            val next = available[i]
            previous.sessionId != next.sessionId || next.startedAt - previous.endedAt >= 5 * 60_000L
        } ?: available.size
        val windowEnd = available[boundary - 1].startedAt
        // During replay start a new batch at an existing event, so its sources can be matched
        // without showing later events to earlier batches.
        val nextEvent = if (windowEnd <= firstAt) null else SessionStore.read(context) { db ->
            JournalStore.blocks(db,firstAt + 1,windowEnd + 1,limit=1,ascending=true,recordedOnly=true)
                .firstOrNull()?.at
        }
        val pending = available.take(boundary).takeWhile { nextEvent == null || it.startedAt < nextEvent }
        val count = minOf(limit,pending.size)
        if (com.locusable.admh.speaker.MemorySpeakerJobs.awaitingMatches(context, pending.take(count))) throw SpeakerBatchPending()
        val (recorded, preceding, childTitles) = SessionStore.readSnapshot(context) { db ->
            val first = pending.first()
            val previous = MemoryStore.neighbors(db,first,cutoff).takeWhile { it.id != first.id }
                .filter { it.startedAt >= start && it.text.length <= 500 }
            val notes = JournalStore.blocks(db,start,firstAt + 1,limit=Int.MAX_VALUE,recordedOnly=true)
            Triple(notes,previous,JournalStore.childTitles(db,start,firstAt + 1))
        }
        val window = pending.map { it.id }
        processSummaryPrefix(count, onSingleLimit = { error ->
            checkConfig()
            JournalStore.deferSegment(context, pending.first().id, error.javaClass.simpleName)
        }, onReduce = { size ->
            JournalWork.rememberSize(context,window,size)
        }, onInvalid = { size ->
            // Carry the failed range forward across unrelated successes. The next
            // untouched part gets a smaller trial, without retrying the same input.
            JournalWork.rememberSize(context,window.drop(1),size/2)
            JournalWork.rememberSize(context,window.take(1),1)
        }) { size ->
            val rows = pending.take(size)
            val transcript = rows.joinToString("\n") { entityText(it.text) }
            val terms = ContentIndex.terms(transcript)
            val (all,categories) = SessionStore.readSnapshot(context) { JournalStore.entityCatalog(it) to JournalCategories.list(it) }
            val lookup = EntityLookup(all,all.select(transcript))
            val direct = lookup.pages.filter { page -> page.names.any { mentionsEntity(transcript,it) } }
            // Select by relevance first. Recency and transcript mentions must not reorder an unchanged catalog.
            val byId = recorded.associateBy { it.id }
            val existing = linkedMapOf<String, JournalBlock>()
            val budget = if (size == pending.size) 64 else 24
            val directIds = direct.mapTo(hashSetOf()) { it.id }
            // Score each entry once. The stable sort retains recency for ties.
            val related = recorded.map { block ->
                val matches = ContentIndex.terms(block.title + " " + block.body.takeLast(240))
                    .count { it in terms }
                block to (matches + block.pages.count { it in directIds } * 3)
            }.sortedByDescending { it.second }.take(budget / 2).map { it.first }
            for (block in recorded.take(budget / 2) + related) {
                var current: JournalBlock? = block
                while (current != null && current.id !in existing) {
                    existing[current.id] = current
                    current = byId[current.parent]
                }
            }
            // A matching parent alone cannot tell the model which existing aspect to update.
            val roots = existing.keys.toSet()
            for (block in recorded) {
                if (existing.size >= budget) break
                if (block.parent in roots) existing.putIfAbsent(block.id,block)
            }
            val (evidence, lastSources, memberships) = SessionStore.readSnapshot(context) { db ->
                val ids = existing.mapValues { JournalStore.sourceIds(db, it.key) }
                Triple(ids,ids.mapValues { (_, list) -> list.lastOrNull()?.let { MemoryStore.read(db,it) } },
                    JournalCategories.links(db,existing.keys))
            }
            val refs = JournalInput(rows,existing,evidence,all.pages,categories,zone)
            val prior = eventRows(existing.values.sortedBy { it.at }) {
                refs.prior(it,lastSources[it.id],memberships[it.id].orEmpty()).apply {
                    if (it.id in childTitles) put("has_topics",true)
                }
            }
            val parts = buildList {
                add(refs.settings(ConversationMemory.read(context).text))
                prior.chunked(8).forEach { add(JSONObject().put("existing_blocks",JSONArray(it))) }
                add(refs.catalog(lookup.pages))
                val replies = SessionStore.read(context) { MemoryStore.replies(it,rows,cutoff) }
                add(refs.transcripts(preceding,replies))
            }

            var pageDescriptions = emptyMap<String,String>()
            var submittedEvents = false
            val tool = StructuredResultTool("organize_journal",
                "只提交值得回看、查找或跟进的新信息，合并同一方面的原文，延续相关议题。没有值得记录的内容时提交空数组。",
                AppPrompts.Journal.organize,organizationSchema(),onSubmission = { args ->
                    val events = args.optJSONArray("events")
                    if (events != null) {
                        check(!submittedEvents || events.length() > 0) { "Empty correction after a non-empty journal submission" }
                        submittedEvents = events.length() > 0
                    }
                }) {
                val restored = refs.restore(it)
                val drafts = parse(restored,rows,lookup.pages,existing,categories,memberships,childTitles)
                if (drafts.isEmpty()) require(restored.getJSONArray("page_descriptions").length()==0)
                val texts = rows.associate { row -> row.id to row.text }
                lookup.checkNew(drafts.flatMap { d -> groundedEntities(d.newPages + d.people,d.sources.map(texts::getValue)) },
                    drafts.flatMap { d -> d.entities })
                pageDescriptions = parsePageDescriptions(restored,rows,drafts,lookup.pages)
                drafts
            }
            val checkpoint = TaskCheckpoint(context)
            val payload = input(*parts.toTypedArray())
            val result = checkpoint.run(config,payload,tool,refs.binding()) { checked ->
                val tools = evidenceTools(context,refs,cutoff) + lookup.tool(context,refs.pages::code)
                runTaskAgent(config,payload,checked,request=request,tools=tools,background=true)
            }
            checkConfig()
            JournalStore.commit(context,rows,result,pageDescriptions,all,categories)
            checkpoint.clear()
        }
        return false
    }

    suspend fun finishDueDays(context: Context, checkConfig: suspend () -> Unit, now: ZonedDateTime,
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null): Boolean =
        drainMemoryBatches { finishDay(context,checkConfig,now,generate) }

    suspend fun finishDay(context: Context, checkConfig: suspend () -> Unit,
        now: ZonedDateTime = ZonedDateTime.now(),
        generate: (suspend (Context, List<JournalBlock>) -> String)? = null): Boolean {
        val today = MemoryDay(now.toLocalDate(), now.zone)
        val until = if (now < today.summaryTime) today.start else today.end
        val day = SessionStore.read(context) { db ->
            if (!JournalWork.ready(db,JournalWork.PROVIDER)) return@read null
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

    internal fun summaryTool(minBodyParagraphs: Int = 0) = StructuredResultTool("summarize_journal",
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
            return write(input(payload), summaryTool(minimum))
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

    data class Answer(val text: String, val links: List<String>, val proposal: String,
        val target: JournalBlock?, val choices: List<String>, val changes: List<JournalChange>,
        val confirmation: JournalProposal? = null, val autoApplyAllowed: Boolean = false, val deletion: Boolean = false) {
        val newNote get() = target == null && proposal.isNotBlank() && confirmation == null && changes.isEmpty()
    }

    internal fun parseChanges(edits: JSONArray, read: Map<String,JournalBlock>): List<JournalChange> =
        List(edits.length(), edits::getJSONObject).groupBy { it.getString("id") }.map { (id, group) ->
            val original = requireNotNull(read[id]) { "请先读取要修改的日记" }
            if (group.all { it.getString("action") == "replace" }) {
                JournalChange.replace(original,group.map { edit ->
                    require(edit.optString("title").isEmpty()) { "局部替换不要提交整条标题" }
                    JournalReplacement(edit.getString("field"),edit.getString("before"),
                        edit.getString("after"),edit.optBoolean("all"))
                })
            } else {
                require(group.size == 1) { "同一条记录不能同时替换、重命名或删除" }
                val edit = group.single()
                require(listOf("field","before","after","all").none(edit::has)) { "局部替换请用 replace" }
                val title = edit.getString("title").trim()
                val delete = edit.getString("action") == "delete"
                require(if (delete) title.isEmpty() else edit.getString("action") == "rename" && title.length in 1..4000)
                JournalChange(original,if (delete) null else title)
            }
        }

    // The isolated reviewer has only a verdict tool and never receives the conversation history.
    internal suspend fun checkWrite(config: AiConfig, data: JSONObject,
        request: suspend (AiConfig, AiProfile, JSONObject) -> String): Boolean {
        val check = StructuredResultTool("check_journal_write", "独立核对当前请求与待执行的更改。",
            AppPrompts.Journal.checkJournalWrite, JsonSchema.obj(
                "task_number" to JSONObject().put("type", "integer"),
                "operation" to JsonSchema.string(data.getJSONObject("change").getString("operation")),
                "decision" to JsonSchema.string("explicit", "unclear", "not_requested"),
            )) { result ->
            require(result.getInt("task_number") == data.getInt("task_number"))
            result.getString("decision")
        }
        val decision = try {
            withTimeoutOrNull(15_000) {
                runTaskAgent(config, input(data), check, request = request, maxRequests = 1)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null // Verification unavailable. Leave the proposal for manual review.
        }
        require(decision != "not_requested") { "当前请求未授权这项修改，请按原话回答，不提交这项方案。" }
        return decision == "explicit"
    }

    suspend fun ask(context: Context, question: String, config: AiConfig,
        preview: (String) -> Unit = {},
        turn: JournalTurn = JournalTurn(question),
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = { settings, profile, body ->
            preview("")
            val stream = JournalAnswerStream(preview)
            ResponsesClient.requestToolStream(settings, profile, body) { name, delta ->
                if (name == "answer_journal") stream.append(delta)
            }
        },
        progress: (String) -> Unit): Answer = withContext(Dispatchers.IO) {
        require(question == turn.question && !turn.finished)
        val read = mutableMapOf<String,JournalBlock>()
        val knownPages = mutableMapOf<String,JournalPage>()
        val details = mutableMapOf<String, JournalBlock>()
        val policy = JournalWritePolicy(turn,read,details) { row ->
            JournalStore.hasUniqueTitle(RecordingDatabase.get(context).readableDatabase, row)
        }
        val schema = JsonSchema.obj("answer" to JsonSchema.string(),"links" to strings(),"proposal" to JsonSchema.string(),
            "task_number" to JSONObject().put("type","integer").put("description","有任务清单时填当前 in_progress 项的 number"),
            "confirmation_id" to JsonSchema.string().put("description","当前任务准备好的修改方案编号"),
            "edit_id" to JsonSchema.string(),"choices" to strings(),
            "changes" to JsonSchema.array(JsonSchema.obj("id" to JsonSchema.string(),
                "action" to JsonSchema.string("delete","rename","replace"),"title" to JsonSchema.string(),
                "field" to JsonSchema.string("title","body"),
                "before" to JsonSchema.string().put("minLength",1).put("maxLength",4000),
                "after" to JsonSchema.string().put("maxLength",4000),
                "all" to JSONObject().put("type","boolean"),required=listOf("id","action"))),
            required=listOf("answer","links","proposal"))
        val actions = JournalChangeTools(context,question,read,knownPages,{ turn.current },progress)
        val tool = StructuredResultTool("answer_journal","提交当前任务的回答和相关记录。应用按设置处理确认和执行，然后继续下一项。",AppPrompts.Journal.answer,schema) {
            turn.validateAnswer(it)
            val links = it.getJSONArray("links").ids()
            require(read.keys.containsAll(links) && it.getString("answer").isNotBlank())
            val target = it.optString("edit_id").takeIf(String::isNotBlank)?.let { id -> requireNotNull(read[id]) }
            val proposal = it.getString("proposal").trim()
            val choices = it.optJSONArray("choices")?.ids().orEmpty().filter { choice -> choice.length in 1..100 }.take(4)
            require(proposal.length<=4000 && (target==null || proposal.isNotEmpty()))
            require(choices.isEmpty() || proposal.isEmpty())
            val edits=it.optJSONArray("changes") ?: JSONArray()
            require(edits.length()==0 || (proposal.isEmpty() && choices.isEmpty()))
            val changes = parseChanges(edits,read)
            val id = it.optString("confirmation_id")
            require(id.isBlank() || (changes.isEmpty() && choices.isEmpty() && proposal.isEmpty() && target == null))
            val confirmation = actions.select(id,clarifying=choices.isNotEmpty())
            val answer = Answer(it.getString("answer"),links.toList(),proposal,target,choices,changes,confirmation)
            policy.review(id, answer) { data -> checkWrite(config, data, request) }
        }
        val recent = turn.history ?: SessionStore.read(context) { JournalStore.messages(it,limit=11) }.also { turn.history = it }
        val current = recent.firstOrNull()?.takeIf { it.user && it.text == question }
        val history = recent.drop(if (current == null) 0 else 1).take(10)
        val now = turn.now ?: (current?.let { java.time.Instant.ofEpochMilli(it.at).atZone(java.time.ZoneId.systemDefault()) }
            ?: ZonedDateTime.now()).also { turn.now = it }
        val time = ConversationTime(now)
        val conversation = history.asReversed().chunked(2).map { pair ->
            JSONObject().put("history", JSONArray(pair.map {
                JSONObject().put("role", if (it.user) "user" else "assistant").put("text", it.text.take(1200))
                    .put("truncated",it.text.length > 1200).put("message_id",it.id).put("time",time.local(it.at))
            }))
        } + JSONObject().put("question", question).put("now", now.toString()).put("task_list", turn.state())
        val semantic = ToolDefinition(time.schema(JsonSchema.obj("query" to JsonSchema.string().put("maxLength",300).put("minLength",1))),
            "用自然语言找语义相关的转写片段，最多返回 8 条候选。用原文和声纹核对发言者。") { args ->
            val q = args.getString("query")
            progress(appText(R.string.j_find_semantic, q))
            val range = time.bounds(args)
            val matches = MemoryVectors.search(context,q,range.first,range.second,limit=8,endedBy=now.toInstant().toEpochMilli())
            JSONObject().put("query_range", time.describe(range)).put("matches",JSONArray(matches.map { it.json(false).put("time",time.local(it.startedAt)) }))
        }
        val catalog = JournalToolCatalog(processingTools(context,time,progress) +
            conversationTools(context,time,read,details,progress) + journalSearchTools(context,time,read,knownPages,{ turn.current },progress) +
            policy.guard(actions.tools(time,read)) + ("semantic_sources" to semantic)) { progress(appText(it)) }
        fun taskStarted(count: Int) {
            if (count > 1) progress(turn.action.ifBlank { appText(R.string.j_task_progress, turn.index + 1, count) })
        }
        if (turn.planned) taskStarted(turn.size)
        val planner = turn.planner({ actions.multiplePlans }) { count ->
            actions.discardPlans()
            taskStarted(count)
        }
        runTaskAgent(config,input(*conversation.toTypedArray()),tool,request=request,maxRequests=16,
            scope={ "${turn.planned}:${turn.size}:${time.scopeKey()}:${JournalStore.changes.value}:${MemoryStore.changes.value}" },
            tools=turn.sources.tools(catalog.tools) + (JournalTurn.PLAN to planner),
            availableTools = { listOf(JournalTurn.PLAN) + catalog.available() },
            requiredTool = { JournalTurn.PLAN.takeIf { turn.needsPlan } })
    }

    data class ChangeResult(val number: Int, val request: String, val applied: Boolean, val result: String)

    fun localReport(results: List<ChangeResult>) = results.joinToString("\n") {
        if (it.applied) appText(R.string.j_action_saved,it.result)
        else it.request + " · " + it.result
    }

    suspend fun reportChanges(config: AiConfig, results: List<ChangeResult>,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): String {
        if (results.any { !it.applied }) return localReport(results)
        val rows = results.map { result ->
            JSONObject().put("number",result.number).put("request",result.request)
                .put("status",if (result.applied) "applied" else "failed").put("result",result.result)
        }
        val numbers = JsonSchema.array(JSONObject().put("type","integer"))
        val report = StructuredResultTool("report_changes","根据应用的执行结果答复用户。",
            AppPrompts.Journal.reportChanges, JsonSchema.obj("applied" to numbers, "failed" to numbers,
                "answer" to JsonSchema.string().put("minLength",1).put("maxLength",2000))) { args ->
            for (status in listOf("applied","failed")) {
                val expected = rows.filter { it.getString("status") == status }.map { it.getInt("number") }
                val ids = args.getJSONArray(status)
                require(List(ids.length(),ids::getInt).sorted() == expected.sorted()) {
                    "按实际执行结果逐项核对 $status 的编号，不能漏项、重复或改变状态。"
                }
            }
            args.getString("answer").trim().also { require(it.isNotEmpty()) }
        }
        return runTaskAgent(config,input(JSONObject().put("results",JSONArray(rows))),report,
            request=request,maxRequests=2)
    }
}
