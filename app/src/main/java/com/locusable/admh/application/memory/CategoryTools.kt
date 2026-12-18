package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONArray
import org.json.JSONObject

internal val categoryToolDirectory = mapOf(
    "list_categories" to "按标签页顺序查看分类、描述、图标、记录数和主体数",
    "list_category_icons" to "查看图标目录和建议图标",
    "create_category" to "新建日记分类",
    "update_category" to "修改分类名称、描述或图标",
    "delete_category" to "删除分类，保留日记",
    "reorder_categories" to "调整分类顺序",
    "list_category_entries" to "查询分类中的日记",
    "get_entry_categories" to "查看一条日记的分类",
    "set_entry_categories" to "增减一条日记的分类",
)

internal fun categoryTools(context: Context, time: ConversationTime, blocks: Map<String,JournalBlock>,
    read: MutableMap<String,JournalBlock>,
    plan: (JSONObject,String,suspend (JSONObject) -> JournalProposal?) -> ToolDefinition<JSONObject>
): Map<String,ToolDefinition<JSONObject>> = buildMap {
    var catalog: List<JournalCategory>? = null
    val inspected = mutableMapOf<String,Pair<JournalBlock,Map<String,String>>>()
    fun categories() = requireNotNull(catalog) { "先用 list_categories 读取分类目录" }
    fun category(args: JSONObject) = requireNotNull(categories().find { it.id == args.getString("category_id") }) {
        "请选择目录中的可编辑分类，待办固定"
    }
    fun JSONObject.ids(key: String): List<String> {
        val values = getJSONArray(key)
        return List(values.length(),values::getString)
    }
    fun description(name: String) = categoryToolDirectory.getValue(name)
    fun id() = JsonSchema.string().put("minLength",1)
    val name = id().put("maxLength",40)
    val rule = id().put("maxLength",500)
    put("list_categories",ToolDefinition(JsonSchema.obj(),description("list_categories")) {
        SessionStore.readSnapshot(context) { db ->
            val rows = JournalCategories.list(db)
            if (catalog != rows) inspected.clear()
            catalog = rows
            val counts = JournalStore.categoryCounts(db)
            JSONObject().put("fixed_first","todo").put("categories",JSONArray(rows.map {
                JSONObject().put("category_id",it.id).put("name",it.name).put("description",it.description)
                    .put("icon_key",it.icon).put("entry_count",counts[it.id]?.first ?: 0)
                    .put("subject_count",counts[it.id]?.second ?: 0)
            }))
        }
    })
    put("list_category_icons",ToolDefinition(JsonSchema.obj("name" to name,"description" to rule,required=emptyList()),
        description("list_category_icons")+"。按语义选最贴切的 icon_key，仅供参考。") { args ->
        JSONObject().put("icons",categoryIconCatalog())
            .put("suggested",CategoryIcons.suggest(args.optString("name"),args.optString("description")).key)
    })
    put("create_category",plan(JsonSchema.obj("name" to name,"description" to rule,"icon_key" to categoryIconSchema(),
        required=listOf("name","description")),description("create_category")+"。先查重，省略图标时本地匹配。") { args ->
        val title = args.getString("name")
        val text = args.getString("description")
        JournalCategories.save(context,categories(),null,title,text,
            args.optString("icon_key",CategoryIcons.suggest(title,text).key))
    })
    put("update_category",plan(JsonSchema.obj("category_id" to id(),"name" to name,"description" to rule,
        "icon_key" to categoryIconSchema(),required=listOf("category_id")),description("update_category")+"。省略未变字段。") { args ->
        val old = category(args)
        JournalCategories.save(context,categories(),old,args.optString("name",old.name),
            args.optString("description",old.description),args.optString("icon_key",old.icon))
    })
    put("delete_category",plan(JsonSchema.obj("category_id" to id()),description("delete_category")) { args ->
        JournalCategories.delete(context,categories(),category(args))
    })
    put("reorder_categories",plan(JsonSchema.obj("category_ids" to JsonSchema.array(id())),
        description("reorder_categories")+"。提供全部可编辑分类的 ID，不含待办。") { args ->
        JournalCategories.reorder(context,categories(),args.ids("category_ids"))
    })
    put("list_category_entries",ToolDefinition(time.schema(JsonSchema.obj("category_id" to id(),"query" to JsonSchema.string(),
        "latest_per_subject" to JSONObject().put("type","boolean"),
        "subject_block_id" to id(),
        "offset" to JSONObject().put("type","integer").put("minimum",0),required=listOf("category_id"))),
        description("list_category_entries")+"。先 list_categories。默认返回历史明细。列表用 latest_per_subject=true 取每个主体最新命中。指定已读的 subject_block_id 查看该分类中同一主体的历史。按 next_offset 翻页，截断时 read_journal。") { args ->
        val id = category(args).id
        val offset = args.optInt("offset")
        val (from,until) = time.bounds(args)
        val subject = args.optString("subject_block_id").takeIf { it.isNotBlank() }?.let {
            requireNotNull(read[it] ?: blocks[it]) { "先读取主体日记" }
        }
        val result = JSONObject().put("query_range",time.describe(from to until))
        val rows = SessionStore.readSnapshot(context) { db ->
            require(categories()==JournalCategories.list(db)) { "请刷新分类目录" }
            if (subject != null) require(JournalStore.blocks(db,id=subject.id,category=id).singleOrNull() == subject) {
                "日记已变更或不属于这个分类，请重新读取"
            }
            JournalStore.blocks(db,from,until,query=args.optString("query"),category=id,offset=offset,limit=11,
                latestPerSubject=args.optBoolean("latest_per_subject"),historyOf=subject,
                totals={ entries,subjects -> result.put("entry_count",entries).put("subject_count",subjects) })
        }
        result.put("entries",JSONArray(rows.take(10).map { row ->
            read[row.id] = row
            JSONObject().put("id",row.id).put("time",time.local(row.at)).put("title",row.title)
                .put("parent_id",row.parent).put("body",row.body.take(800)).put("truncated",row.body.length>800)
        })).put("has_more",rows.size>10).put("next_offset",offset+minOf(10,rows.size))
    })
    put("get_entry_categories",ToolDefinition(JsonSchema.obj("block_id" to id()),description("get_entry_categories")) { args ->
        val id = args.getString("block_id")
        val row = requireNotNull(read[id] ?: blocks[id]) { "先读取日记" }
        val links = SessionStore.readSnapshot(context) { db ->
            require(categories()==JournalCategories.list(db) && JournalStore.blocks(db,id=id).singleOrNull()==row) {
                "先刷新分类目录和日记"
            }
            JournalCategories.links(db,listOf(id))[id].orEmpty()
        }
        inspected[id] = row to links
        JSONObject().put("category_ids",JSONArray(links.filterValues { it!="excluded" }.keys.sorted()))
            .put("excluded_ids",JSONArray(links.filterValues { it=="excluded" }.keys.sorted()))
    })
    put("set_entry_categories",plan(JsonSchema.obj("block_id" to id(),"add_ids" to JsonSchema.array(id()),
        "remove_ids" to JsonSchema.array(id())),description("set_entry_categories")+"。不增或不减填空数组。") { args ->
        val (row,links) = requireNotNull(inspected[args.getString("block_id")]) { "先用 get_entry_categories 检查归类" }
        val add = args.ids("add_ids")
        val remove = args.ids("remove_ids")
        val active = links.filterValues { it!="excluded" }.keys
        require(active.containsAll(remove) && add.none { it in active })
        JournalCategories.adjust(context,categories(),row,links,active+add-remove.toSet())
    })
}
