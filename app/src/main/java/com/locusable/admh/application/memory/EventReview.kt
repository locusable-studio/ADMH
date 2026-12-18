package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import com.locusable.admh.ai.ResponsesClient
import com.locusable.admh.application.agent.StructuredResultTool
import com.locusable.admh.application.agent.runTaskAgent
import com.locusable.admh.application.agent.TaskCheckpoint
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.prompts.AppPrompts
import com.locusable.admh.tools.JsonSchema
import java.time.Instant
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

internal object EventReview {
    private const val batchLimit = 80

    internal fun reviewInput(snapshot: ReviewSnapshot): ReviewSnapshot {
        if (snapshot.rows.size <= batchLimit) return snapshot
        val evidence = snapshot.sources.values.flatten().toHashSet()
        if (evidence.isEmpty()) return snapshot
        val included = hashSetOf<String>()
        for (session in snapshot.rows.groupBy { it.sessionId }.values) {
            for ((i, row) in session.withIndex()) {
                if (row.id !in evidence) continue
                for (j in maxOf(0, i - 2)..minOf(session.lastIndex, i + 2)) included.add(session[j].id)
            }
        }
        check(included.containsAll(evidence))
        return snapshot.copy(rows = snapshot.rows.filter { it.id in included })
    }

    private fun indices() = JsonSchema.array(JSONObject().put("type","integer")
        .put("minimum",0).put("maximum",Int.MAX_VALUE)).put("minItems",1)

    private fun fields() = arrayOf(
        "category_ids" to JsonSchema.array(JsonSchema.string()),
        "people" to personNamesSchema(),
        "entities" to entityDecisionsSchema(),
        "title" to JsonSchema.string().put("minLength",1).put("maxLength",300),
        "body" to JsonSchema.string().put("maxLength",4000)
    )

    private fun JSONArray.numbers() = List(length()) { getInt(it) }
    private fun JSONObject.people() = getJSONArray("people").let { names ->
        List(names.length(),names::getString).toSet()
    }
    private fun JSONObject.title() = getString("title").trim().also { require(it.isNotEmpty()) }

    internal fun tool(snapshot: ReviewSnapshot, through: Int = snapshot.rows.size,
        lookup: EntityLookup? = null): StructuredResultTool<List<ReviewedEvent>> {
        val roots = snapshot.ranges
        val owners = roots.associate { it.id to it.id }.toMutableMap()
        val evidence = roots.associate { it.id to hashSetOf<String>() }
        for (block in snapshot.blocks) {
            val owner = owners[block.id] ?: owners.getValue(requireNotNull(block.parent))
            owners[block.id] = owner
            evidence.getValue(owner).addAll(snapshot.sources.getValue(block.id))
        }
        val texts = snapshot.rows.take(through).associate { it.id to it.text }
        val topic = JsonSchema.obj(*fields(),"sources" to indices(),required=listOf("title","body","people","sources","category_ids"))
        val event = JsonSchema.obj(*fields(),"roots" to indices(),"topics" to JsonSchema.array(topic),
            required=listOf("title","body","people","roots","topics","category_ids"))
        return StructuredResultTool("review_events","重新归纳完整事件，合并散落的议题并保留原文依据。",
            AppPrompts.Journal.review, JsonSchema.obj("events" to JsonSchema.array(event))) { result ->
            val events = result.getJSONArray("events")
            val used = mutableSetOf<Int>()
            val pages = lookup?.pages.orEmpty().associateBy { it.id }
            val mentions = mutableSetOf<String>()
            fun JSONObject.mentions(ids: Set<String>) = groundedEntities(people(),ids.map(texts::getValue)).also {
                mentions.addAll(it)
            }
            val output = List(events.length()) { i ->
                val e = events.getJSONObject(i)
                val members = e.getJSONArray("roots").numbers().map {
                    require(it in roots.indices && used.add(it)) { "初稿编号无效或重复" }
                    roots[it].id
                }
                require(members.isNotEmpty())
                val allowed = members.flatMapTo(hashSetOf()) { evidence.getValue(it) }.intersect(texts.keys)
                val topics = e.getJSONArray("topics")
                ReviewedEvent(members,e.title(),e.getString("body").trim(),List(topics.length()) { j ->
                    val t = topics.getJSONObject(j)
                    val sources = t.getJSONArray("sources").numbers().map {
                        require(it in snapshot.rows.indices) { "原文序号越界" }
                        snapshot.rows[it].id.also { id ->
                            require(it < through && id in allowed) { "议题只能引用所属 roots 的原文编号" }
                        }
                    }.toSet()
                    require(sources.isNotEmpty())
                    ReviewedTopic(t.title(),t.getString("body").trim(),sources,t.mentions(sources),
                        t.entityDecisions(sources,texts,pages),t.categoryIds(snapshot.categories))
                },e.mentions(allowed),e.entityDecisions(allowed,texts,pages),e.categoryIds(snapshot.categories))
            }
            require(used.size == roots.size) { "每条初稿都必须归入一个事件" }
            if (through == snapshot.rows.size) {
                for (event in output) {
                    val tracked = snapshot.blocks.filter { owners[it.id] in event.roots && it.kind == "note" }.flatMap { block ->
                        snapshot.categoryLinks[block.id].orEmpty().filterValues { it != "excluded" }.keys.map {
                            (it to block.title.trim()) to snapshot.sources.getValue(block.id)
                        }
                    }.groupBy({ it.first },{ it.second })
                    for ((key,sets) in tracked) {
                        val distinct = sets.filter { it.isNotEmpty() }.distinct()
                        if (distinct.size < 2 || distinct.flatten().toSet().size != distinct.sumOf { it.size }) continue
                        val topicsForSubject = event.topics.filter { key.first in it.categories }
                        require(distinct.all { ids -> topicsForSubject.any { topic ->
                            topic.sources.any(ids::contains) && distinct.none { other -> other != ids && topic.sources.any(other::contains) }
                        } }) { "同一分类的多次独立记录须保留各自的来源和时间，请拆为独立事件或议题：${key.second}" }
                    }
                }
            }
            lookup?.checkNew(mentions,output.flatMap { it.entities + it.topics.flatMap { t -> t.entities } })
            output
        }
    }

    private fun input(snapshot: ReviewSnapshot, start: Int, end: Int, previous: List<ReviewedEvent>,
        preferences: String, lookup: EntityLookup): JSONArray {
        val zone = ZoneId.systemDefault()
        val indices = snapshot.rows.mapIndexed { index, row -> row.id to index }.toMap()
        val roots = snapshot.ranges.mapIndexed { i, range -> range.id to i }.toMap().toMutableMap()
        val drafts = JSONArray()
        for (b in snapshot.blocks) {
            val root = roots[b.id] ?: roots.getValue(checkNotNull(b.parent))
            roots[b.id] = root
            val ids = snapshot.sources.getValue(b.id).map(indices::getValue).filter { it in start until end }
            if (b.parent != null && ids.isEmpty()) continue
            drafts.put(JSONObject().put("root",root).put("kind",b.kind).put("title",b.title)
                .put("category_ids",JSONArray(snapshot.categoryLinks[b.id].orEmpty().filterValues { it!="excluded" }.keys.sorted()))
                .put("excluded_category_ids",JSONArray(snapshot.categoryLinks[b.id].orEmpty().filterValues { it=="excluded" }.keys.sorted()))
                .put("page_ids",JSONArray(b.pages.sorted()))
                .put("excluded_page_ids",JSONArray(snapshot.excluded[b.id].orEmpty().sorted()))
                .put("body",b.body.take(300)).put("sources",JSONArray(ids)))
        }
        val segments = JSONArray()
        for (i in start until end) {
            val row = snapshot.rows[i]
            val self = row.speakerIsSelf && row.speaker.status == "matched"
            val time = Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDateTime().withNano(0)
            segments.put(JSONArray().put(i).put(time.toString()).put(if (self) "本人" else "未知")
                .put(row.text).put(row.id))
        }
        val prior = previous.map { event ->
            JSONObject().put("roots",JSONArray(event.roots.map(roots::getValue))).put("title",event.title)
                .put("category_ids",JSONArray(event.categories.sorted()))
                .put("entities",JSONArray(event.entities.map { it.json() }))
                .put("body",event.body).put("people",JSONArray(event.people)).put("topics",JSONArray(event.topics.map { topic ->
                    JSONObject().put("title",topic.title).put("body",topic.body).put("people",JSONArray(topic.people))
                        .put("category_ids",JSONArray(topic.categories.sorted()))
                        .put("entities",JSONArray(topic.entities.map { it.json() }))
                        .put("sources",JSONArray(topic.sources.map(indices::getValue)))
                }))
        }
        val content = JSONObject().put("categories",snapshot.categories.categoryInput())
            .put("preferences",preferences).put("pages",lookup.json()).put("previous",JSONArray(prior))
            .put("drafts",drafts).put("segments",segments).put("final_part",end == snapshot.rows.size)
        return JSONArray().put(JSONObject().put("role","user").put("content",content.toString()))
    }

    suspend fun run(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        schedule: (Long) -> Unit, request: suspend (AiConfig,AiProfile,JSONObject) -> String = ResponsesClient::request): Boolean {
        val readyThrough = SessionStore.read(context) { db ->
            db.rawQuery("SELECT min(started_at) FROM journal_pending",null).use {
                if (it.moveToFirst() && !it.isNull(0)) minOf(cutoff,it.getLong(0)) else cutoff
            }
        }
        val ranges = SessionStore.read(context) { EventReviewStore.next(it,readyThrough) }
        if (ranges.isEmpty()) return true
        val due = ranges.maxOf { it.last } + REVIEW_IDLE_MS
        if (readyThrough < due) {
            if (cutoff < due) schedule(due)
            return true
        }
        val (original,catalog) = SessionStore.readSnapshot(context) {
            EventReviewStore.snapshot(it,ranges) to JournalStore.entityCatalog(it)
        }
        val snapshot = reviewInput(original)
        val linked = snapshot.blocks.flatMapTo(hashSetOf()) { it.pages }
        val checkpoint = TaskCheckpoint(context)
        val preferences = ConversationMemory.read(context).text
        var result = emptyList<ReviewedEvent>()
        var start = 0
        while (start < snapshot.rows.size) {
            var end = start
            var chars = 0
            while (end < snapshot.rows.size && end - start < batchLimit) {
                val length = snapshot.rows[end].text.length
                if (end > start && chars + length > 12000) break
                chars += length
                end++
            }
            processSummaryPrefix(end - start) { count ->
                checkConfig()
                val until = start + count
                val prior = result.flatMap { it.entities + it.topics.flatMap { t -> t.entities } }
                val text = snapshot.rows.subList(start,until).joinToString("\n") { it.text }
                val lookup = EntityLookup(catalog,catalog.select(text,linked + prior.map { it.pageId }))
                val payload = input(snapshot,start,until,result,preferences,lookup)
                val ids = snapshot.rows.subList(start,until).mapTo(hashSetOf()) { it.id }
                result = checkpoint.run(config,payload,tool(snapshot,until,lookup)) { checked ->
                    runTaskAgent(config,payload,checked,request=request,tools=evidenceTools(context,ids) + lookup.tool(context))
                }
                start = until
            }
        }
        checkConfig()
        EventReviewStore.commit(context,original,result,catalog)
        checkpoint.clear()
        return false
    }
}
