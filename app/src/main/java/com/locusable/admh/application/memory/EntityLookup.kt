package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal fun entityDecisionsSchema(): JSONObject {
    fun name() = JsonSchema.string().put("maxLength",80)
    return JsonSchema.array(JsonSchema.obj(
        "mention" to name().put("minLength",1),
        "action" to JsonSchema.string("reuse","create","uncertain"),
        "page_id" to JsonSchema.string(), "canonical_name" to name(),
        "sources" to JsonSchema.array(JsonSchema.string()).put("minItems",1),
        "add_alias" to JSONObject().put("type","boolean"),
    )).put("description","逐项处理异写、纠错、歧义和补充实体。sources 始终填直接原文 ID。")
}

internal fun EntityDecision.json() = JSONObject().put("mention",mention)
    .put("action",when { name.isEmpty() -> "uncertain"; pageId.isEmpty() -> "create"; else -> "reuse" })
    .put("page_id",pageId).put("canonical_name",name).put("sources",JSONArray(sources)).put("add_alias",addAlias)

internal fun JSONObject.entityDecisions(sources: Set<String>, texts: Map<String,String>,
    pages: Map<String,JournalPage>): List<EntityDecision> {
    val array = optJSONArray("entities") ?: return emptyList()
    val seen = hashSetOf<Pair<String,String>>()
    return List(array.length()) { i ->
        val item = array.getJSONObject(i)
        val mention = requireNotNull(entityName(item.getString("mention"))) { "mention 必须是原文中的具体称呼" }
        val ids = item.getJSONArray("sources").let { a -> List(a.length(),a::getString).toSet() }
        require(ids.isNotEmpty() && ids.all { id ->
            id in sources && mentionsEntity(entityText(texts.getValue(id)),mention) && seen.add(entityKey(mention) to id)
        }) { "entities[$i] 请逐字引用本条直接原文的称呼和 ID，同一处仅判断一次" }
        val id = item.getString("page_id").trim()
        val name = item.getString("canonical_name").trim()
        val alias = item.getBoolean("add_alias")
        when (item.getString("action")) {
            "reuse" -> {
                val page = requireNotNull(pages[id]) { "请先用 lookup_entities 核对已有页面 ID" }
                require(name.isEmpty() || entityKey(name) == entityKey(page.name)) { "请使用页面当前主名" }
                EntityDecision(mention,page.name,id,ids,alias)
            }
            "create" -> {
                require(id.isEmpty()) { "新实体的 page_id 留空" }
                val canonical = requireNotNull(entityName(name)) { "请填写具体主名" }
                require(closeSpelling(mention,canonical) || ids.any { mentionsEntity(entityText(texts.getValue(it)),canonical) }) {
                    "新主名须有直接原文或明确的转写近误作为依据，不确定时用 uncertain"
                }
                EntityDecision(mention,canonical,"",ids,alias)
            }
            else -> {
                require(id.isEmpty() && name.isEmpty() && !alias) { "uncertain 不指定页面、主名或别名" }
                EntityDecision(mention,"","",ids,false)
            }
        }
    }
}

private fun JournalPage.json(code: String) = JSONObject().put("id",code).put("name",name)
    .put("description",description.take(160)).put("aliases",JSONArray(aliases))

/** One read-only catalog per task. Only IDs actually shown to the model can be selected. */
internal class EntityLookup(val catalog: EntityCatalog, initial: List<JournalPage>) {
    private val visible = initial.associateByTo(linkedMapOf()) { it.id }
    private val asked = hashSetOf<String>()
    val pages get() = visible.values.toList()
    fun json() = JSONArray(pages.sortedBy { it.id }.map { it.json(it.id) })

    fun tool(context: Context, code: (String) -> String = { it }) = "lookup_entities" to ToolDefinition(
        JsonSchema.obj("names" to JsonSchema.array(JsonSchema.string().put("minLength",1).put("maxLength",80))
            .put("minItems",1).put("maxItems",30)),
        "批量查全库主名、别名、近似写法、简称、描述和近期关联标题。一次提交所有待判断的称呼与可能的正确写法。"
    ) { args ->
        val names = args.getJSONArray("names").let { a -> List(a.length(),a::getString).distinctBy(::entityKey) }
        val matches = names.associateWith { catalog.candidates(it) }
        val candidates = matches.values.flatten().distinctBy { it.id }
        val data = SessionStore.read(context) { db ->
            candidates.map { page ->
                val titles = db.rawQuery("""SELECT b.title FROM block_page l JOIN block b ON b.id=l.block_id
                    WHERE l.page_id=? AND l.origin!='excluded' ORDER BY b.occurred_at DESC,b.id LIMIT 2""",
                    arrayOf(page.id)).use { c -> buildList { while (c.moveToNext()) add(c.getString(0).take(80)) } }
                page.json(code(page.id)).put("recent_titles",JSONArray(titles))
            }
        }
        candidates.forEach { visible[it.id] = it }
        JSONObject().put("matches",JSONArray(matches.map { (name,found) ->
            JSONObject().put("mention",name).put("page_ids",JSONArray(found.map { code(it.id) }))
                .put("exact_id",catalog.exact(name)?.id?.let(code).orEmpty())
        })).put("pages",JSONArray(data))
    }

    fun checkNew(names: Collection<String>, decisions: List<EntityDecision>) {
        val resolved = decisions.mapTo(hashSetOf()) { entityKey(it.mention) }
        val implicit = names.mapNotNull(::entityName).distinctBy(::entityKey).filter {
            it.length > 1 && entityKey(it) !in resolved && catalog.owners(it).isEmpty()
        }
        val proposed = decisions.filter { it.name.isNotEmpty() && it.pageId.isEmpty() }
        val batch = (implicit + proposed.map { it.name }).distinctBy(::entityKey)
        val unchecked = implicit.filter { name ->
            catalog.ambiguous(name) || batch.any { entityKey(it) != entityKey(name) && catalog.similar(name,it) }
        }
        val unseen = proposed
            .flatMap { listOf(it.mention,it.name) }.distinctBy(::entityKey).filter { name ->
                catalog.ambiguous(name) && catalog.candidates(name).any { it.id !in visible }
            }
        // Ask once for missing decisions. A repeated bare name stays unresolved at commit.
        val missing = (unchecked.filter { asked.add(entityKey(it)) } + unseen).distinct()
        require(missing.isEmpty()) {
            "这些称呼有近似或已有实体，请批量 lookup_entities 核对后在 entities 明确 reuse、create 或 uncertain：${missing.take(30).joinToString("、")}"
        }
        val selected = mutableMapOf<Pair<String,String>,String>()
        for (decision in decisions) {
            val target = catalog.exact(decision.name)
            val key = entityKey(target?.name ?: decision.name)
            for (source in decision.sources) {
                val old = selected.put(entityKey(decision.mention) to source,key)
                require(old == null || old == key) { "同一段原文的同一称呼必须保持一致，歧义用 uncertain" }
            }
            if (decision.name.isEmpty()) continue
            require(catalog.owners(decision.mention).all { it.id == target?.id }) {
                "该称呼已归属另一页面，不自动更改归属。请核对或用 uncertain"
            }
        }
    }
}
