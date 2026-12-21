package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.*
import com.locusable.admh.tools.JsonSchema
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
                val page = requireNotNull(pages[id]) { "只能使用当前 pages 目录中的实体 ID，不确定时用 uncertain" }
                require(name.isEmpty() || entityKey(name) == entityKey(page.name)) { "请使用实体当前主名" }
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
                require(id.isEmpty() && name.isEmpty() && !alias) { "uncertain 不指定实体、主名或别名" }
                EntityDecision(mention,"","",ids,false)
            }
        }
    }
}

/** Resolve ambiguity locally. Unknown names cannot make an otherwise valid event wait for another request. */
internal class EntityLookup(private val catalog: EntityCatalog, pages: List<JournalPage>) {
    private val visible = pages.mapTo(hashSetOf()) { it.id }

    fun resolve(drafts: List<EntryDraft>): List<EntryDraft> {
        val decisions = drafts.flatMap { it.entities }
        if (decisions.isEmpty()) return drafts
        checkConsistency(decisions)
        return drafts.map { draft ->
            draft.copy(entities=draft.entities.map { decision ->
                if (decision.pageId.isEmpty() && decision.name.isNotEmpty() &&
                    listOf(decision.mention,decision.name).any { name ->
                        catalog.ambiguous(name) && catalog.candidates(name).any { it.id !in visible }
                    }) decision.copy(name="",addAlias=false)
                else decision
            })
        }
    }

    private fun checkConsistency(decisions: List<EntityDecision>) {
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
                "该称呼已归属另一实体，不自动更改归属。请核对或用 uncertain"
            }
        }
    }
}
