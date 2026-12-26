package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.HighlightVocabulary
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.ui.components.HighlightColor
import org.json.JSONArray
import org.json.JSONObject

internal class JournalChangeTools(
    private val context: Context, private val question: String,
    private val blocks: Map<String,JournalBlock>, private val pages: Map<String,JournalPage>,
    private val progress: (String) -> Unit,
) {
    private val history = mutableMapOf<Long,ChangeRecord>()
    private val plans = mutableMapOf<String,JournalProposal>()
    private var planNumber = 0
    var unchanged = false
        private set
    private var attempted = false
    fun prepared() = plans.mapValues { it.value.title }
    fun discardPlans() {
        plans.clear()
        attempted = false
        unchanged = false
    }
    private data class Lookup(val id: String, val result: EntityMatches, val seen: MutableSet<Int> = mutableSetOf())
    private val lookups = mutableMapOf<Pair<String,Pair<Long,Long>>,Lookup>()

    fun select(id: String, clarifying: Boolean = false, failed: Boolean = false): JournalProposal? {
        if ((clarifying || failed) && id.isBlank()) return null
        require(plans.size <= 1) { "当前项有多个修改方案。先加载 task_planning 技能，按用户要求拆解后重新核对每项操作。" }
        if (id.isBlank()) {
            require(!attempted || plans.isEmpty() && unchanged) { "修改尚未提交，请提交对应的 action_id，无法执行时填 task_failed=true 并说明原因。" }
            return null
        }
        val selected = requireNotNull(plans.remove(id)) { "只可使用当前任务返回的 action_id" }
        attempted = false
        return selected
    }

    private fun plan(schema: JSONObject, description: String, prepare: suspend (JSONObject) -> JournalProposal?) =
        ToolDefinition(schema, "$description 将返回的 action_id 原样交给 answer_journal，由应用按设置执行。") { args ->
            attempted = true
            unchanged = false
            val proposal = prepare(args) ?: run {
                unchanged = true
                return@ToolDefinition JSONObject().put("status","already_linked")
            }
            val id = "action_${++planNumber}"
            plans[id] = proposal
            JSONObject().put("action_id",id).put("title",proposal.title)
        }

    private fun block(id: String) = requireNotNull(blocks[id]) { "先读取相关日记" }
    private fun page(id: String) = requireNotNull(pages[id]) { "先用 search_entities 精确核对主名或别名" }
    private fun JSONObject.ids(key: String): List<String> = optJSONArray(key)?.let { List(it.length(),it::getString) }.orEmpty()
    private fun id() = JsonSchema.string().put("minLength",1)
    private fun ids(limit: Int) = JsonSchema.array(id()).put("maxItems",limit)

    private fun findMentions(time: ConversationTime) = ToolDefinition(JsonSchema.obj(
        "name" to id().put("maxLength",80), "offset" to JSONObject().put("type","integer").put("minimum",0),
        required=listOf("name")),
        "按姓名、昵称或实体名找出日记及其直接原文中未关联的提及，自动查已有别名。无需日记 ID。只读，按 next_offset 翻页。") { args ->
        val name = requireNotNull(entityName(args.getString("name"))) { "请提供具体名称" }
        val range = time.bounds()
        progress(searchStep(R.string.j_find_mentions, name))
        val lookup = lookups.getOrPut(name to range) {
            Lookup("mentions_${lookups.size+1}",JournalEntityLinks.find(context,name,range))
        }
        val result = lookup.result
        val offset = args.optInt("offset")
        val batch = result.candidates.drop(offset).take(12)
        val next = offset + batch.size
        JSONObject().put("lookup_id",lookup.id).put("query_range",time.describe(range))
            .put("name",name).put("existing_entity",result.page?.name ?: JSONObject.NULL)
            .put("aliases",JSONArray(result.page?.aliases.orEmpty())).put("description",result.page?.description?.take(200))
            .put("already_linked",result.linked).put("excluded",result.excluded).put("candidate_count",result.candidates.size)
            .put("has_more",next < result.candidates.size).put("next_offset",next)
            .put("candidates",JSONArray(batch.mapIndexed { i,m ->
                val number = offset+i+1
                lookup.seen.add(number)
                JSONObject().put("match_id",number).put("block_id",m.id).put("parent_id",m.parent)
                    .put("title",m.title).put("time",time.local(m.at)).put("excerpt",m.excerpt)
                    .put("from",if (m.sourceId == null) "journal" else "source").put("source_id",m.sourceId)
            }))
    }

    fun tools(time: ConversationTime, read: MutableMap<String,JournalBlock> = mutableMapOf(),
        details: Map<String,JournalBlock> = emptyMap()): Map<String,ToolDefinition<JSONObject>> = buildMap {
        putAll(entryTools(details,::plan))
        putAll(categoryTools(context,time,blocks,read,::plan))
        fun entityId() = id().put("description","本次 search_entities 中 verified_for_edit=true 的实体 P 编号")
        val entityName = id().put("maxLength",80)
        val entityDescription = JsonSchema.string().put("maxLength",4000)
        put("read_entity",ToolDefinition(JsonSchema.obj("entity_id" to id()),"读取实体详情。写入仍须精确核对主名或别名。") { args ->
            val key = args.getString("entity_id")
            val row = SessionStore.readSnapshot(context) { db ->
                requireNotNull(JournalStore.pages(db,true).singleOrNull { it.id == key }) { "实体不存在" }
            }
            JSONObject().put("entity_id",key).put("name",row.name).put("description",row.description)
                .put("aliases",JSONArray(row.aliases)).put("entry_count",row.count)
                .put("created_at",row.createdAt?.let(time::local) ?: JSONObject.NULL).put("verified_for_edit",pages[key] == row)
        })
        put("create_entity",plan(JsonSchema.obj("name" to entityName,"description" to entityDescription,required=listOf("name")),
            "明确要求新建实体时使用，无需关联日记。先查同名和别名。") { args ->
            JournalOrganization.createPage(context,args.getString("name"),args.optString("description").trim())
        })
        put("update_entity",plan(JsonSchema.obj("entity_id" to entityId(),"name" to entityName,
            "description" to entityDescription,required=listOf("entity_id")),
            "只传变化的名称或描述，description 传空字符串可清空。改名保留原名为别名。") { args ->
            val old = page(args.getString("entity_id"))
            JournalOrganization.renamePage(context,old,args.optString("name",old.name),
                if (args.has("description")) args.getString("description").trim() else old.description)
        })
        val aliasArgs = JsonSchema.obj("entity_id" to entityId(),"alias" to id().put("maxLength",80))
        put("create_entity_alias",plan(aliasArgs,
            "给已查到的实体增加尚未被占用的别名或昵称。若明确要将一个已有实体作为另一个实体的别名，核对双方后用 merge_entities。") { args ->
            JournalOrganization.alias(context,page(args.getString("entity_id")),args.getString("alias"),remove=false)
        })
        put("update_entity_alias",plan(JsonSchema.obj("entity_id" to entityId(),"alias" to entityName,"new_alias" to entityName),
            "将一个已有别名 alias 改为 new_alias，保留主名称。") { args ->
            JournalOrganization.updateAlias(context,page(args.getString("entity_id")),args.getString("alias"),args.getString("new_alias"))
        })
        put("delete_entity_alias",plan(aliasArgs,
            "仅移除指定实体的一个已有别名 alias。保留实体、其他别名和全部记录。") { args ->
            JournalOrganization.alias(context,page(args.getString("entity_id")),args.getString("alias"),remove=true)
        })
        put("delete_entity",plan(JsonSchema.obj("entity_id" to entityId()),
            "用户明确要求删除整个实体时，按已核实的实体编号删除该实体及别名、解除全部关联。保留日记和原文。仅删别名用 delete_entity_alias。") { args ->
            JournalOrganization.deletePage(context,page(args.getString("entity_id")))
        })
        put("find_entity_mentions",findMentions(time))
        put("link_entity_mentions",plan(JsonSchema.obj("lookup_id" to id(),
            "match_id" to JSONObject().put("type","integer").put("minimum",1),
            "description" to JsonSchema.string().put("maxLength",200),required=listOf("lookup_id","match_id")),
            "按 find_entity_mentions 的 lookup_id 和核实的 match_id 补建一个实体并追加关联。新实体描述可省略。仅用户要求建立实体或关联时使用。") { args ->
            val lookup = requireNotNull(lookups.values.find { it.id == args.getString("lookup_id") }) { "请先按名称查找提及" }
            val number = args.getInt("match_id")
            require(number in lookup.seen) { "只能选用此次查找已返回的 match_id" }
            JournalEntityLinks.proposeMatch(context,lookup.result,lookup.result.candidates[number-1],args.optString("description"))
        })
        put("extract_journal_entities",ToolDefinition(JsonSchema.obj("block_id" to id(),
            "offset" to JSONObject().put("type","integer").put("minimum",0), required=listOf("block_id")),
            "针对已读日记，取出正文、已有实体和直接原文供你重新提取人物等实体。按 next_offset 读完，补建或关联用 link_journal_entities。") { args ->
            val entry = block(args.getString("block_id"))
            val offset = args.optInt("offset")
            progress(appText(R.string.j_extract_entities))
            SessionStore.readSnapshot(context) { db ->
                require(JournalStore.blocks(db,id=entry.id).singleOrNull()==entry) { "日记已更新，请重新读取" }
                val ids = JournalStore.aiSourceIds(db,entry.id)
                val rows = ids.drop(offset).take(12).map { requireNotNull(MemoryStore.readForAi(db,it)) { "原文已变化，请重新读取" } }
                val linked = JournalStore.pages(db).filter { it.id in entry.pages }
                JSONObject().put("block_id",entry.id).put("title",entry.title).put("body",entry.body)
                    .put("linked",JSONArray(linked.map { p -> JSONObject().put("name",p.name).put("aliases",JSONArray(p.aliases)) }))
                    .put("sources",JSONArray(rows.map { row ->
                        JSONObject().put("source_id",row.id).put("time",time.local(row.startedAt))
                            .put("text",row.text.take(700)).put("truncated",row.text.length>700)
                    })).put("has_more",offset+rows.size<ids.size).put("next_offset",offset+rows.size)
            }
        })
        put("link_journal_entities",plan(JsonSchema.obj("block_id" to id(),"name" to id().put("maxLength",80),
            "description" to JsonSchema.string().put("maxLength",200),required=listOf("block_id","name")),
            "为一篇日记关联一个实体，复用已有主名或别名，缺少时新建。") { args ->
            val entry = block(args.getString("block_id"))
            JournalEntityLinks.propose(context,entry,args.getString("name"),args.optString("description"),question)
        })
        put("search_changes",ToolDefinition(JsonSchema.obj(
            "offset" to JSONObject().put("type","integer").put("minimum",0).put("maximum",100000),required=emptyList()),
            "按最新在前列出对话产生的修改和撤销状态，返回 change_id。") { args ->
            progress(appText(R.string.j_history))
            val offset = args.optInt("offset")
            val entries = SessionStore.read(context) { JournalHistory.list(it,offset) }
            JSONObject().put("changes",JSONArray(entries.take(10).map { row ->
                history[row.id] = row
                JSONObject().put("change_id",row.id).put("time",time.local(row.at)).put("label",row.label)
                    .put("undone",row.undone)
            })).put("has_more",entries.size>10).put("next_offset",offset+minOf(10,entries.size))
        })
        put("undo_changes",plan(JsonSchema.obj("change_id" to JSONObject().put("type","integer").put("minimum",1)),
            "撤销本轮 search_changes 读过的一次修改。") { args ->
            val record = requireNotNull(history[args.getLong("change_id")]) { "请先查看修改历史" }
            JournalHistory.undo(record,appText(R.string.j_undo))
        })
        var preferences: ConversationMemory.Snapshot? = null
        put("read_preference",ToolDefinition(JsonSchema.obj(),"查看用户设置的整理偏好。事实查原文，操作授权以本轮用户请求为准。") {
            progress(appText(R.string.long_term_memory))
            val value = ConversationMemory.read(context)
            preferences = value
            JSONObject().put("preferences",value.text).put("revision",value.revision)
        })
        val revision = JSONObject().put("type","integer").put("minimum",0)
        val preference = JsonSchema.obj("revision" to revision, "text" to id().put("maxLength",ConversationMemory.MAX_LENGTH))
        for (op in listOf("create","update","delete")) {
            val tool = "${op}_preference"
            put(tool,plan(if (op == "delete") JsonSchema.obj("revision" to revision) else preference,
                JournalToolRegistry.directory.getValue(tool) + "。先 read_preference，沿用 revision。修改传完整新内容。") { args ->
                val next = if (op == "delete") "" else args.getString("text").trim().also { require(it.isNotEmpty()) }
                val old = requireNotNull(preferences) { "先用 read_preference 读取当前偏好" }
                require((op == "create") == old.text.isEmpty()) { "请核对当前偏好是否为空" }
                require(ConversationMemory.fits(next) && old.revision == args.getLong("revision") && old.text != next &&
                    ConversationMemory.read(context) == old) { "请重新读取并核对偏好版本和内容" }
                val detail = listOf(old.text,next.ifBlank { appText(R.string.j_clear_text) }).filter(String::isNotEmpty).joinToString("\n↓\n")
                JournalHistory.propose(context,appText(R.string.j_change_preferences),detail,ChangeScope(preference=true),op=="delete",
                    { require(ConversationMemory.read(context)==old) }) { app ->
                    check(ConversationMemory.replace(app,old.revision,next))
                }
            })
        }
        val color = JsonSchema.string(*HighlightColor.entries.map { it.name }.toTypedArray())
        put("read_highlight_word",ToolDefinition(JsonSchema.obj("term" to id()),"按词条读取高亮颜色。") { args ->
            val term = args.getString("term").trim()
            val entry = requireNotNull(HighlightVocabulary.load(context).entries.singleOrNull { it.key.equals(term,true) }) { "没有此高亮词" }
            JSONObject().put("word",entry.key).put("color",entry.value)
        })
        put("create_highlight_word",plan(JsonSchema.obj("term" to id(),"color" to color,required=listOf("term")),
            "新增一个高亮词，只影响显示。") { changeHighlightWord("create",it) })
        put("update_highlight_word",plan(JsonSchema.obj("term" to id(),"new_term" to id(),"color" to color,required=listOf("term")),
            "修改一个高亮词或颜色。") { changeHighlightWord("update",it) })
        put("delete_highlight_word",plan(JsonSchema.obj("term" to id()),
            "移除一个高亮词。") { changeHighlightWord("delete",it) })
        put("correct_entity_links",plan(JsonSchema.obj("block_id" to id(),
            "remove_entity_id" to id(),"add_entity_id" to id(),"distinct_name" to id().put("maxLength",80),
            "description" to id().put("maxLength",400),required=listOf("block_id")),
            "调整指定日记与实体的关联。对同名不同人，从错误实体移出并关联已知正确实体，或用 distinct_name 和 description 明确区分。") { args ->
            val remove = args.optString("remove_entity_id").takeIf(String::isNotBlank)?.let(::page)
            val add = args.optString("add_entity_id").takeIf(String::isNotBlank)?.let(::page)
            JournalOrganization.correctLink(context,block(args.getString("block_id")),remove,add,
                args.optString("distinct_name").trim(),args.optString("description").trim())
        })
        put("merge_entities",plan(JsonSchema.obj("from_entity_id" to id(),"to_entity_id" to id()),
            "用户明确指定两个实体是同一对象及保留方向时使用，包括明确将前一个实体设为后者的别名。迁移全部关联和别名，保留后者。仅名称冲突不得合并。") { args ->
            JournalOrganization.mergePages(context,page(args.getString("from_entity_id")),page(args.getString("to_entity_id")))
        })
        val max = 12
        val group = JsonSchema.obj("title" to id().put("maxLength",300),"body" to JsonSchema.string().put("maxLength",4000),
            "child_ids" to ids(200),"source_ids" to ids(500),"entity_ids" to ids(200),"category_ids" to ids(200),required=listOf("title","body"))
        put("reorganize_events",plan(JsonSchema.obj("root_ids" to ids(max).put("minItems",1),
            "events" to JsonSchema.array(group).put("minItems",1).put("maxItems",max)),
            "重新归纳同一天的顶层笔记事件。合并为一个时自动保留原文及子记录。拆分须将全部直接子记录 child_ids 与根记录直接原文 source_ids 各分配一次，按内容分配原根实体 entity_ids 和有效分类 category_ids，不得遗漏或新增。") { args ->
            val events = args.getJSONArray("events")
            val groups = List(events.length()) { i ->
                val e = events.getJSONObject(i)
                EventGroup(e.getString("title").trim(),e.getString("body").trim(),e.ids("child_ids"),e.ids("source_ids"),
                    e.ids("entity_ids").toSet(),e.ids("category_ids").toSet())
            }
            JournalOrganization.organize(context,args.ids("root_ids").map(::block),groups)
        })
    }

    private suspend fun changeHighlightWord(op: String, args: JSONObject): JournalProposal {
        val old = HighlightVocabulary.load(context)
        val term = args.getString("term").trim()
        val next = args.optString("new_term",term).trim()
        require(op == "update" || !args.has("new_term"))
        require((term in old) == (op != "create")) { "请核对词条是否已经存在" }
        require(!args.has("color") || op != "delete")
        val color = args.optString("color",old[term] ?: "RED")
        fun updated(words: Map<String,String>) = (words - term).toMutableMap().apply {
            if (op != "delete") {
                require(keys.none { it.equals(next, ignoreCase = true) }) { "高亮词已存在" }
                put(next,color)
            }
            require(HighlightVocabulary.fits(keys) && keys.all(HighlightVocabulary::validTerm)) { "高亮词无效或超出上限" }
        }
        require(updated(old) != old) { "词条没有变化" }
        val scope = ChangeScope(vocabulary="highlight",words=setOf(term,next))
        fun show(word: String, value: String?) = when (value) {
            null -> "—"
            else -> word + " · " + appText(HighlightColor.valueOf(value).label)
        }
        val detail = show(term,old[term]) + " → " + show(next,updated(old)[next])
        val title = appText(R.string.j_change_highlight)
        return JournalHistory.propose(context,"$title · $detail","",scope,false,{
            val now = HighlightVocabulary.load(context)
            require(scope.words.all { now[it] == old[it] })
        }) { app ->
            JournalHistory.saveWords(app,updated(HighlightVocabulary.load(app)))
        }
    }
}
