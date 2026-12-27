package com.locusable.admh.application.memory

import android.content.Context
import androidx.annotation.StringRes
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.tools.ToolWork
import org.json.JSONArray
import org.json.JSONObject

internal fun searchStep(@StringRes action: Int, vararg terms: String?): String = buildString {
    append(appText(action))
    for (term in terms.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()) {
        append(" · ").append(term)
    }
}

internal data class SearchWindow(val offset: Int, val size: Int, val ascending: Boolean) {
    companion object {
        fun schema(base: JSONObject) = base.apply {
            getJSONObject("properties")
                .put("order", JsonSchema.string("asc","desc").put("description","asc 从最早开始，desc 从最新开始，默认 desc"))
                .put("position", JSONObject().put("type","integer").put("minimum",1).put("maximum",100001)
                    .put("description","按过滤后的时间顺序取第 N 条，从 1 开始，不能同时传 offset"))
        }

        fun from(args: JSONObject): SearchWindow {
            require(!args.has("position") || !args.has("offset")) { "position 与 offset 互斥" }
            val nth = args.has("position")
            val offset = if (nth) args.getInt("position") - 1 else args.optInt("offset")
            require(offset in 0..100000)
            return SearchWindow(offset, if (nth) 1 else 10, args.optString("order") == "asc")
        }
    }
}

internal fun JSONObject.withMatch(row: JournalBlock, query: String, history: Map<String,Pair<Long,String>>,
    time: ConversationTime): JSONObject = apply {
    put("revision",row.revision)
    if (query.isBlank()) return@apply
    val old = history[row.id]
    val (field,value) = when {
        old != null -> "fact_history" to old.second
        row.title.contains(query,true) -> "title" to row.title
        row.body.contains(query,true) -> "body" to row.body
        else -> "entity" to ""
    }
    put("matched_field",field)
    if (old != null) put("matched_at",time.local(old.first))
    if (value.isNotBlank()) {
        val start = (value.indexOf(query,ignoreCase=true) - 60).coerceAtLeast(0)
        put("matched_excerpt",value.drop(start).take(query.length + 120))
    }
}

internal fun journalSearchTools(context: Context, time: ConversationTime, read: MutableMap<String, JournalBlock>,
    knownPages: MutableMap<String, JournalPage>, currentRequest: () -> String = { "" },
    clarification: () -> String? = { null }, authorizePlace: suspend (JSONObject) -> Boolean = { false },
    progress: (String) -> Unit): Map<String,ToolDefinition<JSONObject>> {
    fun keyword() = JsonSchema.string().put("maxLength",300).put("description","精确查询只传一个连续短语。语义查询可用多个关键词。浏览列表时省略。")
    fun offset() = JSONObject().put("type","integer").put("minimum",0).put("maximum",100000)
    fun pageSearch(semantic: Boolean): ToolDefinition<JSONObject> {
        val schema = if (semantic) JsonSchema.obj("query" to keyword().put("minLength",1))
            else JsonSchema.obj("query" to keyword(),"offset" to offset(),
                "date_basis" to JsonSchema.string(*EntityDateBasis.entries.map { it.key }.toTypedArray())
                    .put("description","选定日期后，默认 journal 查关联日记，created 查确切创建时间，first_journal 查最早关联日记的时间。翻页沿用同一条件。"),
                required=emptyList())
        return ToolDefinition.read(schema, if (semantic) "按语义找名称、别名或描述相关的实体，最多 10 个候选。日期限定关联日记。按创建时间和精确数量查找用 search_entities。"
            else "查实体列表和数量，可按名称、别名或描述检索。按日期查先用 resolve_search_date_range，浏览省略 query。默认返回期间日记涉及的实体，查新增传 date_basis=created。") { args ->
            val query = args.optString("query").trim()
            require(!semantic || query.isNotEmpty())
            progress(searchStep(R.string.j_find_pages, query))
            var verified: JournalPage? = null
            ToolWork(load = {
                val vector = if (semantic) JournalVectors.embed(context, query) else null
                fun exact(page: JournalPage) = page.name.equals(query,true) || page.aliases.any { it.equals(query,true) }
                val range = time.selectedRange()
                val key = args.optString("date_basis",EntityDateBasis.JOURNAL.key)
                val basis = requireNotNull(EntityDateBasis.entries.find { it.key == key }) { "无效的 date_basis" }
                require(range != null || basis == EntityDateBasis.JOURNAL) { "先用 resolve_search_date_range 选定日期" }
                var incomplete = false
                val matches = SessionStore.readSnapshot(context) { db ->
                    val all = JournalStore.pages(db,includeUnlinked=range == null || basis == EntityDateBasis.CREATED,range=range,basis=basis)
                    if (basis == EntityDateBasis.CREATED && range != null && range.first < range.second) {
                        // For legacy entities an update is an upper bound, never a creation timestamp.
                        incomplete = db.rawQuery("SELECT 1 FROM page WHERE created_at IS NULL AND updated_at>=? LIMIT 1",
                            arrayOf(range.first.toString())).use { it.moveToFirst() }
                    }
                    if (semantic) {
                        val byId = all.associateBy { it.id }
                        JournalVectors.rank(db,true,query,vector,0L to Long.MAX_VALUE).mapNotNull(byId::get).take(10)
                    } else if (query.isEmpty()) all else all.filter { page ->
                        page.name.contains(query,true) || page.description.contains(query,true) || page.aliases.any { it.contains(query,true) }
                    }.let { if (range != null) it else it.sortedByDescending(::exact) }
                }
                val start = args.optInt("offset")
                val batch = matches.drop(start).take(10)
                val exactTarget = if (semantic || range != null) null else matches.singleOrNull(::exact)
                JSONObject().apply {
                    if (semantic) put("candidates_only",true)
                    else put("total",matches.size).put("has_more",start + batch.size < matches.size).put("next_offset",start + batch.size)
                    if (range != null) {
                        put("date_basis",basis.key)
                        put("query_range",time.describe(range))
                        if (basis == EntityDateBasis.CREATED) put("creation_history_complete",!incomplete)
                    }
                    put("entities",JSONArray(batch.map {
                        if (it == exactTarget) verified = it
                        JSONObject().put("entity_id",it.id).put("name",it.name).put("description",it.description.take(600))
                            .put("exact_name_or_alias",exact(it))
                            .put("verified_for_edit",it == exactTarget)
                            .put("created_at",it.createdAt?.let(time::local) ?: JSONObject.NULL)
                            .put("aliases",JSONArray(it.aliases)).put("entry_count",it.count)
                    }))
                }
            }, commit = { verified?.let { knownPages[it.id] = it } })
        }
    }
    fun journalSearch(semantic: Boolean, type: String? = null): ToolDefinition<JSONObject> {
        val schema = JsonSchema.obj(
            "query" to keyword().apply { if (semantic) put("minLength",1) },
            "entity_id" to JsonSchema.string().put("description","限定与实体的关联，日期仍按日记记录时间，与实体创建时间、说话人无关"),
            "kind" to JsonSchema.string(*journalKinds.toTypedArray()),
            "done" to JSONObject().put("type","boolean").put("description","仅筛选待办，true 已完成，false 未完成"),
            "roots_only" to JSONObject().put("type","boolean").put("description","只查顶层事件，不重复计入子议题"),
            "self_only" to JSONObject().put("type","boolean").put("description","筛选至少一段来源匹配本人声纹的记录，行动者按原文判断"),
            required = if (semantic) listOf("query") else emptyList())
        if (!semantic) SearchWindow.schema(schema).getJSONObject("properties").put("offset",offset())
        if (type != null) with(schema.getJSONObject("properties")) {
            remove("kind")
            remove("roots_only")
            if (type == "subtopic") remove("done")
            put("parent_id",JsonSchema.string().put("minLength",1))
        }
        return ToolDefinition.read(schema, if (type != null) JournalToolRegistry.directory.getValue("search_${type}s")
            else if (semantic) "按语义找相关日记、事件或议题，支持范围、关联实体和类型筛选。最多 10 个候选，不能用于计数或排序。"
            else "按记录时间、关联实体、类型、来源和关键词精确查日记。无参数时按最新在前，每页 10 条。") { args ->
            val q = args.optString("query").trim()
            require(!semantic || q.isNotEmpty())
            val window = SearchWindow.from(args)
            val page = args.optString("entity_id").takeIf(String::isNotBlank)
            val kind = when (type) {
                "todo" -> "todo"
                "subtopic" -> "note"
                else -> args.optString("kind").takeIf(String::isNotBlank)
            }
            val done = if (args.has("done")) args.getBoolean("done") else null
            require(done == null || kind == null || kind == "todo") { "done 仅适用于待办" }
            val roots = args.optBoolean("roots_only")
            val self = args.optBoolean("self_only")
            val range = time.bounds()
            progress(searchStep(R.string.j_find_journal, page?.let { knownPages[it]?.name }, q))
            val loaded = mutableMapOf<String,JournalBlock>()
            ToolWork(load = {
                val vector = if (semantic) JournalVectors.embed(context,q) else null
                SessionStore.readSnapshot(context) { db ->
                    var total = 0
                    val rows = if (semantic) JournalVectors.rank(db,false,q,vector,range,page,kind,roots,self,done)
                        .take(10).mapNotNull { JournalStore.blocks(db,id=it).singleOrNull() }
                    else JournalStore.blocks(db,range.first,range.second,page,q,limit=window.size+1,offset=window.offset,
                        ascending=window.ascending,kind=kind,rootsOnly=roots,selfOnly=self,done=done,
                        parent=args.optString("parent_id").takeIf(String::isNotBlank),childrenOnly=type=="subtopic",
                        totals={ count,_ -> total=count })
                    val batch = rows.take(window.size)
                    val query = if (semantic) "" else q
                    val history = JournalFacts.matchHistory(db,batch,query)
                    JSONObject().put("query_range",time.describe(range)).apply {
                        if (semantic) put("candidates_only",true)
                        else put("total",total).put("has_more",rows.size > window.size).put("next_offset",window.offset + batch.size)
                        put("blocks",JSONArray(batch.map {
                            loaded[it.id] = it
                            JSONObject().put("id",it.id).put("title",it.title).put("body",it.body.take(1500))
                                .put("truncated",it.body.length > 1500)
                                .put("parent_id",it.parent).put("source_ids",JSONArray(JournalStore.aiSourceIds(db,it.id)))
                                .put("entity_ids",JSONArray(it.pages))
                                .put("kind",it.kind).put("done",it.done).put("time",time.local(it.at)).withMatch(it,query,history,time)
                        }))
                    }
                }
            }, commit = { read.putAll(loaded) })
        }
    }
    return mapOf("search_entities" to pageSearch(false),"semantic_entities" to pageSearch(true),
        "search_recording_places" to recordingPlaceTool(context, time, currentRequest, clarification, authorizePlace, progress),
        "search_todos" to journalSearch(false,"todo"),"search_subtopics" to journalSearch(false,"subtopic"),
        "search_journal" to journalSearch(false),"semantic_journal" to journalSearch(true))
}
