package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiProfile
import kotlinx.coroutines.CancellationException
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

internal object DraftReview {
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

    private fun tool(snapshot: ReviewSnapshot, lookup: EntityLookup, start: Int, end: Int):
        StructuredResultTool<Pair<List<ReviewedEvent>,JSONArray>> {
        val roots = snapshot.ranges
        val owners = roots.associate { it.id to it.id }.toMutableMap()
        val evidence = roots.associate { it.id to hashSetOf<String>() }
        for (block in snapshot.blocks) {
            val owner = owners[block.id] ?: owners.getValue(requireNotNull(block.parent))
            owners[block.id] = owner
            evidence.getValue(owner).addAll(snapshot.sources.getValue(block.id))
        }
        val sessions = snapshot.rows.associate { it.id to it.sessionId }
        val texts = snapshot.rows.subList(0,end).associate { it.id to it.text }
        val topic = JsonSchema.obj(*fields(),"sources" to indices(),required=listOf("title","body","people","sources","category_ids"))
        val event = JsonSchema.obj(*fields(),"roots" to indices(),"topics" to JsonSchema.array(topic),
            required=listOf("title","body","people","roots","topics","category_ids"))
        return StructuredResultTool("review_events","重新归纳完整事件，合并散落的议题并保留原文依据。",
            AppPrompts.Journal.review, JsonSchema.obj("events" to JsonSchema.array(event))) { result ->
            val events = result.getJSONArray("events")
            if (events.length()==0) {
                require(start == 0 && end == snapshot.rows.size) { "分段复核时请保留已归纳的内容" }
                return@StructuredResultTool emptyList<ReviewedEvent>() to events
            }
            val used = mutableSetOf<Int>()
            val pages = lookup.pages.associateBy { it.id }
            fun JSONObject.mentions(ids: Set<String>) = groundedEntities(people(),ids.map(texts::getValue))
                .filterTo(mutableSetOf()) { lookup.catalog.exact(it)?.id in pages }
            val output = List(events.length()) { i ->
                val e = events.getJSONObject(i)
                val members = e.getJSONArray("roots").numbers().map {
                    require(it in roots.indices && used.add(it)) { "初稿编号无效或重复" }
                    roots[it].id
                }
                require(members.isNotEmpty())
                val allowed = members.flatMapTo(hashSetOf()) { evidence.getValue(it) }.intersect(texts.keys)
                if (members.size > 1) require(allowed.map { sessions.getValue(it) }.distinct().size == 1)
                val topics = e.getJSONArray("topics")
                ReviewedEvent(members,e.title(),e.getString("body").trim(),List(topics.length()) { j ->
                    val t = topics.getJSONObject(j)
                    val sources = t.getJSONArray("sources").numbers().map {
                        require(it in snapshot.rows.indices) { "原文序号越界" }
                        snapshot.rows[it].id.also { id ->
                            require(id in allowed) { "议题只能引用所属 roots 的原文编号" }
                        }
                    }.toSet()
                    require(sources.isNotEmpty())
                    ReviewedTopic(t.title(),t.getString("body").trim(),sources,t.mentions(sources),
                        t.entityDecisions(sources,texts,pages),t.categoryIds(snapshot.categories))
                },e.mentions(allowed),e.entityDecisions(allowed,texts,pages),e.categoryIds(snapshot.categories))
            }
            require(used.size == roots.size) { "每条初稿都必须归入一个事件" }
            if (end == snapshot.rows.size) for (event in output) {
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
            // A single review request has no lookup round. Leave new entities to extraction.
            require(output.flatMap { it.entities + it.topics.flatMap { t -> t.entities } }
                .all { !it.addAlias && (it.pageId.isNotEmpty() || it.name.isEmpty()) })
            output to events
        }
    }

    private fun input(snapshot: ReviewSnapshot, start: Int, end: Int, previous: JSONArray,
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
        val sessionIds = snapshot.rows.map { it.sessionId }.distinct()
        for (i in start until end) {
            val row = snapshot.rows[i]
            val self = row.speakerIsSelf && row.speaker.status == "matched"
            val time = Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDateTime().withNano(0)
            segments.put(JSONArray().put(i).put(time.toString()).put(if (self) "本人" else "未知")
                .put(row.text).put(row.id).put(sessionIds.indexOf(row.sessionId)))
        }
        val from = snapshot.rows[start].startedAt - 90_000
        val through = snapshot.rows[end-1].endedAt + 90_000
        val context = JSONArray(snapshot.context.filter { it.startedAt in from..through }.map { row ->
            JSONArray().put(Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDateTime().toString())
                .put(row.text.take(400)).put(sessionIds.indexOf(row.sessionId))
        })
        val content = JSONObject().put("categories",snapshot.categories.categoryInput())
            .put("preferences",preferences).put("pages",lookup.json()).put("nearby_context",context)
            .put("drafts",drafts).put("segments",segments)
            .put("previous",previous).put("final_part",end == snapshot.rows.size)
        return JSONArray().put(JSONObject().put("role","user").put("content",content.toString()))
    }

    // null: no settled evidence yet. false: keep the head in place. true: committed.
    suspend fun run(context: Context, cutoff: Long, config: AiConfig, checkConfig: suspend () -> Unit,
        request: suspend (AiConfig,AiProfile,JSONObject) -> String): Boolean? {
        val (snapshot,catalog) = SessionStore.readSnapshot(context) { db ->
            val next = JournalReview.next(db,cutoff) ?: return@readSnapshot null
            next to JournalStore.entityCatalog(db)
        } ?: return null
        if (!SessionStore.read(context) { JournalWork.ready(it,JournalWork.REVIEW) && JournalWork.ready(it,JournalWork.PROVIDER) })
            return false
        val linked = snapshot.blocks.flatMapTo(hashSetOf()) { it.pages }
        val lookup = EntityLookup(catalog,catalog.select(snapshot.rows.joinToString("\n") { it.text },linked))
        val preferences = ConversationMemory.read(context).text
        val checkpoint = TaskCheckpoint(context)
        val binding = JSONArray(snapshot.ranges.map { listOf(it.id,it.version) }).toString()
        var events = emptyList<ReviewedEvent>()
        var previous = JSONArray()
        var start = 0
        // Carry one validated result forward. Only the final part changes the journal.
        while (start < snapshot.rows.size) {
            var end = start
            var chars = 0
            while (end < snapshot.rows.size && end-start < 80) {
                chars += snapshot.rows[end].text.length
                if (end > start && chars > 12000) break
                end++
            }
            checkConfig()
            val payload = input(snapshot,start,end,previous,preferences,lookup)
            val part = try {
                checkpoint.run(config,payload,tool(snapshot,lookup,start,end),binding) { checked ->
                    runTaskAgent(config,payload,checked,request=request,maxRequests=1,background=true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Invalid output keeps the draft and version pending, just like a failed request.
                if (!recordServiceFailure(context,error)) {
                    SessionStore.locked(context) { db ->
                        JournalWork.fail(db,JournalWork.REVIEW,System.currentTimeMillis())
                    }
                }
                return false
            }
            events = part.first
            previous = part.second
            start = end
        }
        checkConfig()
        val saved = JournalReview.commit(context,snapshot,events,catalog,cutoff)
        if (saved) checkpoint.clear()
        return saved
    }
}
