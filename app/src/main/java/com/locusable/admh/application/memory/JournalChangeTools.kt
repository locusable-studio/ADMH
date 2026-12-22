package com.locusable.admh.application.memory

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.data.session.ConversationMemory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import com.locusable.admh.ui.components.HighlightColor
import org.json.JSONArray
import org.json.JSONObject

internal class JournalChangeTools(
    private val context: Context, question: String,
    private val blocks: Map<String,JournalBlock>, private val pages: Map<String,JournalPage>,
    private val currentRequest: () -> String = { question },
    private val clarification: () -> String? = { null },
    private val progress: (String) -> Unit,
) {
    private val history = mutableMapOf<Long,ChangeRecord>()
    private val plans = mutableMapOf<String,JournalProposal>()
    private var planNumber = 0
    val multiplePlans get() = plans.size > 1
    fun discardPlans() = plans.clear()
    private data class Lookup(val id: String, val result: EntityMatches, val seen: MutableSet<Int> = mutableSetOf())
    private val lookups = mutableMapOf<Pair<String,Pair<Long,Long>>,Lookup>()

    fun select(id: String, clarifying: Boolean = false): JournalProposal? {
        if (clarifying && id.isBlank()) return null
        require(!multiplePlans) { "当前项有多个修改方案。用 plan_tasks 细分后重新核对各项，或用 choices 澄清。" }
        if (id.isBlank()) {
            require(plans.isEmpty()) { "还有未提交的修改，请提交对应的 confirmation_id，或用 choices 澄清。" }
            return null
        }
        return requireNotNull(plans.remove(id)) { "只可使用当前任务准备的 confirmation_id" }
    }

    private fun plan(schema: JSONObject, description: String, prepare: suspend (JSONObject) -> JournalProposal?) =
        ToolDefinition(schema, "$description 只准备方案，需在 answer_journal 原样提交 confirmation_id，由应用按设置执行。") { args ->
            val proposal = prepare(args) ?: return@ToolDefinition JSONObject().put("status","already_linked")
            progress(proposal.title)
            val id = "plan_${++planNumber}"
            plans[id] = proposal
            JSONObject().put("confirmation_id",id).put("title",proposal.title).put("status","prepared")
        }

    private fun block(id: String) = requireNotNull(blocks[id]) { "先读取相关日记" }
    private fun page(id: String) = requireNotNull(pages[id]) { "先用 search_entities 精确核对主名或别名" }.also { page ->
        val request = listOfNotNull(currentRequest(),clarification()).joinToString("\n")
        require((page.aliases + page.name).any { mentionsEntity(request,it) } || request.contains(id)) {
            "本项任务未明确指定该实体，请先让用户明确主名或别名"
        }
    }
    private fun namedPage(args: JSONObject): JournalPage {
        val name = args.getString("name").trim()
        return requireNotNull(pages.values.singleOrNull { it.name.equals(name,true) }) {
            "先用 search_entities 精确查找实体名称或别名，使用返回的主名称，不能用描述中的名字"
        }.let { page(it.id) }
    }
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

    fun tools(time: ConversationTime, read: MutableMap<String,JournalBlock> = mutableMapOf()): Map<String,ToolDefinition<JSONObject>> = buildMap {
        putAll(categoryTools(context,time,blocks,read,::plan))
        put("rename_entity",plan(JsonSchema.obj("name" to id(),"new_name" to id().put("maxLength",80)),
            "修改实体主名称。name 用 search_entities 返回的当前主名称，new_name 用用户指定的新名称。原名自动保留为别名，允许把自己的别名设为主名称。保留关联和原文，不合并实体。") { args ->
            JournalOrganization.renamePage(context,namedPage(args),args.getString("new_name"))
        })
        val aliasArgs = JsonSchema.obj("name" to id(),"alias" to id().put("maxLength",80))
        put("add_entity_alias",plan(aliasArgs,
            "给已查到的实体增加一个别名或昵称。name 用主名称，alias 用用户给出的称呼。保留主名称、已有记录和原文，不合并实体。") { args ->
            JournalOrganization.alias(context,namedPage(args),args.getString("alias"),remove=false)
        })
        put("remove_entity_alias",plan(aliasArgs,
            "仅移除 name 对应实体的一个已有别名 alias。保留实体、其他别名和全部记录。") { args ->
            JournalOrganization.alias(context,namedPage(args),args.getString("alias"),remove=true)
        })
        put("delete_entity",plan(JsonSchema.obj("name" to id()),
            "用户明确要求删除整个实体时，按已核实的主名称删除该实体及别名、解除全部关联。保留日记和原文。仅删别名用 remove_entity_alias。") { args ->
            JournalOrganization.deletePage(context,namedPage(args))
        })
        put("find_entity_mentions",findMentions(time))
        put("link_entity_mentions",plan(JsonSchema.obj("lookup_id" to id(),
            "match_ids" to JsonSchema.array(JSONObject().put("type","integer").put("minimum",1))
                .put("minItems",1).put("maxItems",50),
            "description" to JsonSchema.string().put("maxLength",200),required=listOf("lookup_id","match_ids")),
            "按 find_entity_mentions 的 lookup_id 和核实的 match_id 补建一个实体并追加关联。新实体描述可省略。仅用户要求建立实体或关联时使用。") { args ->
            val lookup = requireNotNull(lookups.values.find { it.id == args.getString("lookup_id") }) { "请先按名称查找提及" }
            val indices = args.getJSONArray("match_ids")
            val selected = List(indices.length()) { i ->
                val number = indices.getInt(i)
                require(number in lookup.seen) { "只能选用此次查找已返回的 match_id" }
                lookup.result.candidates[number-1]
            }
            JournalEntityLinks.proposeMatches(context,lookup.result,selected,args.optString("description"))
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
        val entity = JsonSchema.obj("name" to id().put("maxLength",80),
            "description" to JsonSchema.string().put("maxLength",200),required=listOf("name"))
        val assignment = JsonSchema.obj("block_id" to id(),
            "entities" to JsonSchema.array(entity).put("minItems",1).put("maxItems",20))
        put("link_journal_entities",plan(JsonSchema.obj("assignments" to
            JsonSchema.array(assignment).put("minItems",1).put("maxItems",50)),
            "逐条指定日记及其实体，每个 block_id 只填一次。复用主名或别名，缺少时新建。只给实体名时改用 find_entity_mentions 和 link_entity_mentions。") { args ->
            val assignments = args.getJSONArray("assignments")
            val links = linkedMapOf<JournalBlock,List<EntityLink>>()
            for (i in 0 until assignments.length()) {
                val row = assignments.getJSONObject(i)
                val entry = block(row.getString("block_id"))
                require(entry !in links) { "同一篇日记的实体须放在一起" }
                val entities = row.getJSONArray("entities")
                links[entry] = List(entities.length()) { j ->
                    val item = entities.getJSONObject(j)
                    EntityLink(item.getString("name"),item.optString("description"))
                }
            }
            JournalEntityLinks.propose(context,links,currentRequest())
        })
        put("list_changes",ToolDefinition(JsonSchema.obj(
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
            "撤销本轮 list_changes 读过的一次修改。") { args ->
            val record = requireNotNull(history[args.getLong("change_id")]) { "请先查看修改历史" }
            require(!record.undone) { "该修改已经撤销" }
            JournalHistory.undo(record,appText(R.string.j_undo))
        })
        put("remember_preference",plan(JsonSchema.obj(
            "revision" to JSONObject().put("type","integer").put("minimum",0),
            "text" to JsonSchema.string(),"evidence" to id()),
            "用户明确要求时更新整理偏好。先 read_long_term_memory，传最新 revision、完整新偏好和本轮用户连续原话 evidence。") { args ->
            val evidence = args.getString("evidence").trim()
            val next = args.getString("text").trim()
            val old = ConversationMemory.read(context)
            require(evidence.isNotEmpty() && evidence in currentRequest() && ConversationMemory.fits(next))
            require(old.revision == args.getLong("revision") && old.text != next) { "先核对偏好版本和内容" }
            val detail = listOf(old.text,next.ifBlank { appText(R.string.j_clear_text) }).filter(String::isNotEmpty).joinToString("\n↓\n")
            JournalHistory.propose(context,appText(R.string.j_change_preferences),detail,ChangeScope(preference=true),false,
                { require(ConversationMemory.read(context)==old) }) { app ->
                check(ConversationMemory.replace(app,old.revision,next))
            }
        })
        put("change_vocabulary",plan(JsonSchema.obj(
            "vocabulary" to JsonSchema.string("custom","highlight"),"operation" to JsonSchema.string("create","edit","delete"),
            "term" to id(),"new_term" to id(),"color" to JsonSchema.string(*HighlightColor.entries.map { it.name }.toTypedArray()),
            required=listOf("vocabulary","operation","term")),
            "按用户要求维护单个转写纠错词或高亮词。term 为正确写法，修改可传 new_term，高亮可传 color。原文不变。",::vocabulary))
        put("correct_entity_links",plan(JsonSchema.obj("block_ids" to ids(50).put("minItems",1),
            "remove_entity_id" to id(),"add_entity_id" to id(),"distinct_name" to id().put("maxLength",80),
            "description" to id().put("maxLength",400),required=listOf("block_ids")),
            "调整指定日记与实体的关联。对同名不同人，从错误实体移出并关联已知正确实体，或用 distinct_name 和 description 明确区分。") { args ->
            val remove = args.optString("remove_entity_id").takeIf(String::isNotBlank)?.let(::page)
            val add = args.optString("add_entity_id").takeIf(String::isNotBlank)?.let(::page)
            JournalOrganization.correctLinks(context,args.ids("block_ids").map(::block),remove,add,
                args.optString("distinct_name").trim(),args.optString("description").trim())
        })
        put("merge_entities",plan(JsonSchema.obj("from_entity_id" to id(),"to_entity_id" to id()),
            "仅在用户明确要求合并指代同一对象的两个实体时，将前者合并到后者。保留别名，不改原文。") { args ->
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

    private suspend fun vocabulary(args: JSONObject): JournalProposal {
        val name = args.getString("vocabulary")
        val old = JournalHistory.vocabulary(context,name)
        val term = args.getString("term").trim()
        val op = args.getString("operation")
        val next = args.optString("new_term",term).trim()
        require(op == "edit" || !args.has("new_term"))
        require((term in old) == (op != "create") && (term == next || next !in old)) { "请核对词条是否已经存在" }
        require(!args.has("color") || (name == "highlight" && op != "delete"))
        val color = if (name=="custom") "" else args.optString("color",old[term] ?: "RED")
        fun updated(words: Map<String,String>) = (words - term).toMutableMap().apply {
            if (op != "delete") put(next,color)
            require(CustomVocabulary.fits(keys) && keys.all(CustomVocabulary::validTerm)) { "词条无效或超过词表上限" }
        }
        require(updated(old) != old) { "词条没有变化" }
        val scope = ChangeScope(vocabulary=name,words=setOf(term,next))
        fun show(word: String, value: String?) = when (value) {
            null -> "—"
            "" -> word
            else -> word + " · " + appText(HighlightColor.valueOf(value).label)
        }
        val detail = show(term,old[term]) + " → " + show(next,updated(old)[next])
        val title = appText(if (name=="custom") R.string.j_change_terms else R.string.j_change_highlight)
        return JournalHistory.propose(context,"$title · $detail","",scope,false,{
            val now = JournalHistory.vocabulary(context,name)
            require(scope.words.all { now[it] == old[it] })
        }) { app ->
            JournalHistory.saveWords(app,name,updated(JournalHistory.vocabulary(app,name)))
        }
    }
}
