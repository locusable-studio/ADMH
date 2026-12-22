package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.*
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.tools.JsonSchema
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal fun journalInput(vararg parts: JSONObject) = JSONArray(parts.map {
    JSONObject().put("role", "user").put("content", it.toString())
})
internal fun journalStrings() = JsonSchema.array(JsonSchema.string())
internal fun JSONArray.journalIds() = List(length()) { getString(it) }.toSet()

internal object JournalSubmission {
    internal fun organizationSchema(): JSONObject {
        val topic = JsonSchema.obj(
            "title" to JsonSchema.string().put("maxLength",300),
            "body" to JsonSchema.string().put("maxLength",4000),
            "kind" to JsonSchema.string(*journalKinds.toTypedArray()),
            "sources" to journalStrings().put("minItems",1),
            "merge_into" to JsonSchema.string().put("description","新增议题填空字符串，更新时填已有议题 B 编号。对照整个事件，只按含义判断。"),
            "resume_topic" to JSONObject().put("type","integer").put("minimum",1),
            "replace" to JSONObject().put("type","boolean"),
            "previous" to JsonSchema.array(JsonSchema.obj(
                "source" to JsonSchema.string(), "quote" to JsonSchema.string().put("maxLength",500))),
            "category_ids" to journalStrings().put("description","符合分类描述的 C 编号"),
            "same_occurrence" to JSONObject().put("type","boolean"),
            "self_commitment" to JsonSchema.string(),
            "pages" to journalStrings(), "new_pages" to journalStrings(),
            "people" to personNamesSchema(), "entities" to entityDecisionsSchema(),
            "related" to journalStrings().put("maxItems",MAX_AUTO_LINKS)
                .put("description","直接前文。历史记录填本次 B 编号，本次提交的议题按 events 和 topics 顺序连续编号 T1、T2…，不计事件标题。无关联填 []。"),
            required=listOf("title","body","kind","pages","sources","people","merge_into","related"))
        val event = JsonSchema.obj(
            "continue_root" to JsonSchema.string().put("description","延续已有事件时填根记录的 B 编号。同场会议换议题也沿用该根记录。"),
            "title" to JsonSchema.string().put("maxLength",300),
            "resume_event" to JSONObject().put("type","integer").put("minimum",1),
            "topics" to JsonSchema.array(topic).put("minItems",1)
                .put("description","同一事件的各个议题。同场轮流汇报按具体事项分别列在此处。"),
            "overview" to JsonSchema.string().put("maxLength",500),
            required=listOf("topics"))
        return JsonSchema.obj(
            "events" to JsonSchema.array(event),
            "page_descriptions" to JsonSchema.array(JsonSchema.obj(
                "id" to JsonSchema.string(), "name" to JsonSchema.string(),
                "description" to JsonSchema.string().put("minLength", 1).put("maxLength", 200),
            )),
            "carry" to journalStrings().put("maxItems",6),
            required=listOf("events","page_descriptions"))
    }

    internal fun parse(json: JSONObject, rows: List<MemorySegment>, pages: List<JournalPage>,
        existing: Map<String,JournalBlock> = emptyMap(), categories: List<JournalCategory> = emptyList(),
        memberships: Map<String,Map<String,String>> = emptyMap(), earlier: List<EntryDraft> = emptyList(),
        existingBlock: (String) -> String = { it }): List<EntryDraft> {
        val merged = hashSetOf<String>()
        fun target(id: String): JournalBlock? {
            if (id.isEmpty()) return null
            return requireNotNull(existing[id]?.takeIf { it.kind == "note" || it.kind == "todo" && !it.done }) { "目标须为已有日记或未完成待办" }
        }
        val allowed = pages.associateBy { it.id }
        val texts = rows.associate { it.id to it.text }
        val sources = rows.associateBy { it.id }
        val events = json.getJSONArray("events")
        val firstGroup = (earlier.mapNotNull { it.change.group }.maxOrNull() ?: 0) + 1
        val parsed = mutableListOf<EntryDraft>()
        val total = (0 until events.length()).sumOf { events.getJSONObject(it).getJSONArray("topics").length() }
        require(total <= 60) { "整批最多 60 个议题" }
        val offset = earlier.sumOf { it.change.topicNumbers.size }
        val local = (1..total).associate { "T$it" to (offset + it) }
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            val topics = event.getJSONArray("topics")
            require(topics.length() > 0) { "每个事件至少一个议题" }
            val updates = List(topics.length()) { target(topics.getJSONObject(it).getString("merge_into")) }
            val roots = updates.mapNotNull { it?.parent ?: it?.id } + listOfNotNull(event.optString("continue_root").takeIf(String::isNotBlank))
            require(roots.distinct().size <= 1) { "同一事件的所有议题必须属于同一根记录" }
            val root = roots.firstOrNull()?.let { requireNotNull(existing[it]) { "请核对事件根记录的 B 编号" } }
            require(root == null || root.parent == null && (root.kind == "note" || updates.all { it == root })) {
                "continue_root 只能指向事件根记录"
            }
            val resume = if (event.has("resume_event")) {
                val group = event.getInt("resume_event")
                require(root == null && earlier.takeLast(6).any { it.change.group == group }) { "只能续接前片的事件编号" }
                group
            } else null
            val title = event.optString("title").trim()
            val overview = event.optString("overview").trim()
            for (j in 0 until topics.length()) {
                val b = topics.getJSONObject(j)
                require(!b.has("resume_topic") || earlier.isNotEmpty()) { "仅可续接前片已有的议题" }
                val ids = b.getJSONArray("sources").journalIds()
                require(ids.isNotEmpty() && sources.keys.containsAll(ids)) { "sources 只能引用直接支持该记录的本批原文 ID" }
                val number = offset + parsed.size + 1
                val links = b.getJSONArray("related").journalIds()
                val localLinks = links.mapNotNullTo(linkedSetOf(),local::get)
                require(number !in localLinks) { "议题不能引用自己" }
                val history = links.filterNot(local::containsKey).map { code ->
                    requireNotNull(existing[existingBlock(code)]) { "请引用本次 existing_blocks 中的 B 编号或当前提交的 T 编号" }
                }
                val draft = EntryDraft(b.getString("title").trim(),b.getString("body").trim(),b.getString("kind"),
                    b.getJSONArray("pages").journalIds(),ids,
                    categories = if (b.has("category_ids")) b.categoryIds(categories) else emptySet(),
                    entities = b.entityDecisions(ids,texts,allowed),
                    newPages = b.optJSONArray("new_pages")?.journalIds().orEmpty(),
                    people = b.optJSONArray("people")?.journalIds().orEmpty(),
                    change = EventChange(
                        resumeTopic=if (b.has("resume_topic")) b.getInt("resume_topic") else null,
                        group=if (root == null) resume ?: (firstGroup + i) else null,
                        overview=overview, eventTitle=title, replace=b.optBoolean("replace"),
                        links=history, topicNumbers=setOf(number), linkedTopics=localLinks,
                        previous=previousValues(b,ids,sources)),
                    existingRoot = root.takeIf { updates[j] == null },
                    mergeInto = updates[j])
                draft.mergeInto?.let {
                    require(merged.add(it.id)) { "同一方面只能合并一次" }
                    require(it.parent != null || existing.values.none { child -> child.parent == it.id }) {
                        "已展开的父记录只能汇总，请用 merge_into 指向本次变化的子议题"
                    }
                    require(draft.categories.none { id -> memberships[it.id]?.get(id) == "excluded" }) {
                        "不能重新加入用户移除的分类"
                    }
                    if (draft.categories.isNotEmpty() || memberships[it.id].orEmpty().values.any { state -> state != "excluded" }) {
                        require(b.optBoolean("same_occurrence")) { "分类记录仅合并同一次事实的补充或纠正，填 same_occurrence=true" }
                    }
                    draft.forCommit()
                }
                require(draft.title.length in 1..300 && draft.body.length <= 4000 && draft.kind in journalKinds)
                require(allowed.keys.containsAll(draft.pages))
                val commitment = b.optString("self_commitment").trim()
                val unsupportedTask = draft.kind == "todo" && (commitment.isBlank() || draft.sources.none { id ->
                    val source = sources.getValue(id)
                    source.speakerIsSelf && source.speaker.status == "matched" && source.text.contains(commitment)
                })
                require(!unsupportedTask || draft.mergeInto == null) { "更新待办需有本人明确承诺的依据" }
                parsed.add(if (unsupportedTask) draft.copy(kind = "note") else draft)
            }
        }
        return parsed
    }

    private fun previousValues(block: JSONObject, ids: Set<String>, sources: Map<String,MemorySegment>): List<PriorValue> {
        val values = block.optJSONArray("previous") ?: return emptyList()
        return List(values.length()) { i ->
            val item = values.getJSONObject(i)
            val id = item.getString("source")
            require(id in ids) { "旧值需引用本条的直接证据" }
            val row = sources.getValue(id)
            val quote = item.getString("quote").trim()
            require(quote.length in 1..500 && quote in row.text) { "旧值须逐字摘录自对应原文" }
            PriorValue(row.id,row.startedAt,quote)
        }.distinct().sortedBy { it.at }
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
        require(referenced.all { it in byId }) { "page_descriptions 引用了不在实体目录中的实体" }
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
                "page_descriptions[$index].description 必须为 1–200 字的实体描述"
            }
            val key = if (id.isNotEmpty()) {
                val page = byId[id] ?: throw IllegalArgumentException("page_descriptions[$index].id 不是已知实体")
                val key = normalizedName(page.name)
                require(key in wanted || key in people) { "page_descriptions 只能写本次议题引用或新建的实体" }
                require(normalizedName(canonicalName(name)) == key) { "page_descriptions[$index].name 与实体 ID 对应的名称不一致" }
                key
            } else {
                val key = normalizedName(canonicalName(name))
                require(key in canonical) { "page_descriptions[$index].name 不是本次涉及或 new_pages 声明的实体名称" }
                key
            }
            if (key !in wanted && key !in people) continue
            require(descriptions.put(key, description) == null) { "同一实体在 page_descriptions 中只能出现一次" }
        }
        val missing = wanted.filterKeys { it !in descriptions }.values
        require(missing.isEmpty()) { "page_descriptions 缺少本次涉及实体的描述：${missing.joinToString("、")}" }
        return descriptions.entries.associate { (key, description) -> canonical.getValue(key) to description }
    }
}
