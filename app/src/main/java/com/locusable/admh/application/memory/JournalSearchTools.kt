package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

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

internal fun journalSearchTools(context: Context, time: ConversationTime, read: MutableMap<String, JournalBlock>,
    knownPages: MutableMap<String, JournalPage>, currentRequest: () -> String = { "" },
    progress: (String) -> Unit): Map<String,ToolDefinition<JSONObject>> {
    fun keyword() = JsonSchema.string().put("maxLength",300).put("description","短关键词。浏览列表时省略。")
    fun offset() = JSONObject().put("type","integer").put("minimum",0).put("maximum",100000)
    fun pageSearch(semantic: Boolean): ToolDefinition<JSONObject> {
        val schema = if (semantic) JsonSchema.obj("query" to keyword().put("minLength",1))
            else JsonSchema.obj("query" to keyword(),"offset" to offset(),required=emptyList())
        return ToolDefinition(schema, if (semantic) "按语义找名称、别名或描述相关的页面，最多 10 个候选，只用于定位。"
            else "按名称、别名或描述查找有关联的页面。无关键词时列出所有页面，按 next_offset 翻页。") { args ->
            val query = args.optString("query").trim()
            require(!semantic || query.isNotEmpty())
            progress(appText(R.string.j_find_pages,query.ifEmpty { appText(R.string.j_pages) }))
            val vector = if (semantic) JournalVectors.embed(context, query) else null
            fun exact(page: JournalPage) = page.name.equals(query,true) || page.aliases.any { it.equals(query,true) }
            val matches = SessionStore.readSnapshot(context) { db ->
                val all = JournalStore.pages(db)
                if (semantic) {
                    val byId = all.associateBy { it.id }
                    JournalVectors.rank(db,true,query,vector,0L to Long.MAX_VALUE).take(10).mapNotNull(byId::get)
                } else if (query.isEmpty()) all else all.filter { page ->
                    page.name.contains(query,true) || page.description.contains(query,true) || page.aliases.any { it.contains(query,true) }
                }.sortedByDescending(::exact)
            }
            val start = args.optInt("offset")
            val batch = matches.drop(start).take(10)
            val exactTarget = if (semantic) null else matches.singleOrNull(::exact)
            JSONObject().apply {
                if (semantic) put("candidates_only",true)
                else put("total",matches.size).put("has_more",start + batch.size < matches.size).put("next_offset",start + batch.size)
                put("pages",JSONArray(batch.map {
                    if (it == exactTarget) knownPages[it.id] = it
                    JSONObject().put("page_id",it.id).put("name",it.name).put("description",it.description.take(600))
                        .put("exact_name_or_alias",exact(it))
                        .put("aliases",JSONArray(it.aliases)).put("entry_count",it.count)
                }))
            }
        }
    }
    fun journalSearch(semantic: Boolean): ToolDefinition<JSONObject> {
        val schema = time.schema(JsonSchema.obj(
            "query" to keyword().apply { if (semantic) put("minLength",1) },
            "page_id" to JsonSchema.string().put("description","限定人物或实体的页面关联，与说话人无关"),
            "kind" to JsonSchema.string(*journalKinds.toTypedArray()),
            "roots_only" to JSONObject().put("type","boolean").put("description","只查顶层事件，不重复计入子议题"),
            "self_only" to JSONObject().put("type","boolean").put("description","筛选至少一段来源匹配本人声纹的记录，行动者按原文判断"),
            required = if (semantic) listOf("query") else emptyList()))
        if (!semantic) SearchWindow.schema(schema).getJSONObject("properties").put("offset",offset())
        return ToolDefinition(schema, if (semantic) "按语义找相关日记、事件或议题，支持范围、人物页面和类型筛选。最多 10 个候选，不能用于计数或排序。"
            else "按记录时间、页面、类型、来源和关键词精确查日记。无参数时按最新在前，每页 10 条。") { args ->
            val q = args.optString("query").trim()
            require(!semantic || q.isNotEmpty())
            val window = SearchWindow.from(args)
            val page = args.optString("page_id").takeIf(String::isNotBlank)
            val kind = args.optString("kind").takeIf(String::isNotBlank)
            val roots = args.optBoolean("roots_only")
            val self = args.optBoolean("self_only")
            val range = time.bounds(args)
            val label = listOf(args.optString("date"),args.optString("end_date"),page?.let { knownPages[it]?.name }.orEmpty(),q)
                .filter(String::isNotBlank).joinToString(" · ")
            progress(appText(R.string.j_find_journal, label.ifBlank { appText(if (page == null) R.string.j_recent_records else R.string.j_related) }))
            val vector = if (semantic) JournalVectors.embed(context,q) else null
            SessionStore.readSnapshot(context) { db ->
                var total = 0
                val rows = if (semantic) JournalVectors.rank(db,false,q,vector,range,page,kind,roots,self)
                    .take(10).mapNotNull { JournalStore.blocks(db,id=it).singleOrNull() }
                else JournalStore.blocks(db,range.first,range.second,page,q,limit=window.size+1,offset=window.offset,
                    ascending=window.ascending,kind=kind,rootsOnly=roots,selfOnly=self,totals={ count,_ -> total=count })
                val batch = rows.take(window.size)
                JSONObject().put("query_range",time.describe(range)).apply {
                    if (semantic) put("candidates_only",true)
                    else put("total",total).put("has_more",rows.size > window.size).put("next_offset",window.offset + batch.size)
                    put("blocks",JSONArray(batch.map {
                        read[it.id] = it
                        JSONObject().put("id",it.id).put("title",it.title).put("body",it.body.take(1500))
                            .put("truncated",it.body.length > 1500)
                            .put("parent_id",it.parent).put("source_ids",JSONArray(JournalStore.sourceIds(db,it.id)))
                            .put("page_ids",JSONArray(it.pages))
                            .put("kind",it.kind).put("done",it.done).put("time",time.local(it.at))
                    }))
                }
            }
        }
    }
    return mapOf("search_pages" to pageSearch(false),"semantic_pages" to pageSearch(true),
        "search_recording_places" to recordingPlaceTool(context, time, currentRequest, progress),
        "search_journal" to journalSearch(false),"semantic_journal" to journalSearch(true))
}
