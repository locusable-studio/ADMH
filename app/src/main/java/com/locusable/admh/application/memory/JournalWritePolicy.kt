package com.locusable.admh.application.memory

import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.entityBoundary
import com.locusable.admh.data.memory.mentionsEntity
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject

/** Only the user's current task can grant automatic execution. Unclear requests keep the confirmation UI. */
internal class JournalWritePolicy(
    private val turn: JournalTurn,
    private val read: Map<String,JournalBlock>,
    private val details: Map<String,JournalBlock>,
    private val uniqueTitle: (JournalBlock) -> Boolean,
) {
    data class Decision(val automatic: Boolean, val deletion: Boolean = false)
    private val plans = mutableMapOf<String,Decision>()
    private val categories = mutableMapOf<String,String>()
    private val lookups = mutableMapOf<String,String>()

    fun guard(tools: Map<String, ToolDefinition<JSONObject>>) = tools.mapValues { (name, tool) ->
        tool.copy(execute = { args ->
            val output = tool.execute(args)
            when (name) {
                "list_categories" -> output.getJSONArray("categories").let { rows ->
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        categories[row.getString("category_id")] = row.getString("name")
                    }
                }
                "find_entity_mentions" -> lookups[output.getString("lookup_id")] = output.getString("name")
                in JournalToolCatalog.writeTools -> if (output.has("confirmation_id")) {
                    plans[output.getString("confirmation_id")] = authorize(name,args)
                }
            }
            output
        })
    }

    private fun deletesWhole(request: String, name: String, kind: Regex): Boolean {
        if (name.isBlank()) return false
        val parts = request.split(name,ignoreCase=true,limit=2)
        if (parts.size != 2) return false
        // Reject a title that is only a substring of the target, or a request to delete part of it.
        val surrounding = parts.joinToString(" ")
        return remove.containsMatchIn(surrounding) &&
            kind.replace(remove.replace(surrounding," ")," ").matches(deletionContext)
    }

    // Match the entire target slot, never a word inside the replacement or a longer title.
    private fun matchesEdit(request: String, name: String, change: JournalChange): Boolean {
        if (name.isBlank()) return false
        val start = request.indexOf(name, ignoreCase = true)
        if (start < 0 || !request.take(start).matches(targetPrefix)) return false
        if (!entityBoundary(request, name, start)) return false
        val rest = request.substring(start + name.length)
        if (change.replacements.size > 1) return false
        val edit = change.replacements.singleOrNull()
        val after = edit?.after ?: change.newTitle ?: return false
        val at = if (edit == null) 0 else rest.indexOf(edit.before)
        if (at < 0) return false
        val field = rest.take(at)
        if (!field.matches(fieldContext)) return false
        if (edit != null) {
            val explicitTitle = title.containsMatchIn(field)
            val explicitBody = body.containsMatchIn(field)
            if (explicitTitle && edit.field != "title" || explicitBody && edit.field != "body") return false
            val other = if (edit.field == "title") change.original.body else change.original.title
            if (!explicitTitle && !explicitBody && edit.before in other) return false
            if (edit.all && !all.containsMatchIn(field)) return false
        }
        val tail = rest.substring(at + (edit?.before?.length ?: 0))
        if (after.isEmpty()) return remove.containsMatchIn(field) && tail.matches(end)
        val next = tail.lastIndexOf(after)
        return next >= 0 && tail.take(next).matches(transition) && tail.substring(next + after.length).matches(end)
    }

    private fun authorize(name: String, args: JSONObject): Decision {
        val request = turn.writeRequest()
        val instruction = quoted.replace(request," ")
        fun matches(pattern: Regex) = pattern.containsMatchIn(instruction)
        fun named(value: String?) = !value.isNullOrBlank() &&
            mentionsEntity(request, value)
        fun argument(key: String) = named(args.optString(key))
        fun namedBlock(id: String): Boolean {
            val row = read[id] ?: return false
            return exactMention(request, id) || (exactMention(request, row.title) && uniqueTitle(row))
        }
        fun targets(key: String, matches: (String) -> Boolean): Boolean {
            val ids = args.getJSONArray(key)
            return (0 until ids.length()).all { matches(ids.getString(it)) }
        }
        val deletion = name == "delete_page" || name == "delete_category" || name == "remove_page_alias" ||
            name == "change_vocabulary" && args.optString("operation") == "delete"
        val allow = when (name) {
            "delete_page" -> deletesWhole(request,args.getString("name"),page) && matches(remove)
            "remove_page_alias" -> matches(remove) && matches(alias) && argument("alias")
            "add_page_alias" -> !matches(remove) && (matches(add) || matches(aliasAssignment)) && argument("alias")
            "rename_page" -> matches(edit) && !matches(entry) && argument("new_name")
            "merge_pages" -> matches(merge)
            "reorganize_events" -> (matches(merge) || matches(regroup)) && targets("root_ids",::namedBlock)
            "correct_page_links" -> matches(link) && targets("block_ids",::namedBlock) &&
                (matches(add) || matches(edit) || matches(remove))
            "link_journal_entities" -> matches(link) && args.getJSONArray("assignments").let { rows ->
                (0 until rows.length()).all { namedBlock(rows.getJSONObject(it).getString("block_id")) }
            }
            "link_entity_mentions" -> named(lookups[args.optString("lookup_id")]) && (matches(add) || matches(link))
            "remember_preference" -> matches(preference) && argument("evidence") && argument("text")
            "undo_changes" -> matches(undo) && argument("change_id")
            "change_vocabulary" -> matches(vocabulary) && argument("term") && when (args.getString("operation")) {
                "create" -> matches(add)
                "edit" -> matches(edit) && (!args.has("new_term") || argument("new_term"))
                else -> matches(remove)
            }
            "create_category" -> matches(category) && matches(add) && argument("name")
            "delete_category" -> matches(category) && matches(remove) &&
                deletesWhole(request,categories[args.optString("category_id")].orEmpty(),category)
            "update_category" -> matches(category) && named(categories[args.optString("category_id")]) && matches(edit) &&
                    (!args.has("name") || argument("name")) && (!args.has("description") || argument("description"))
            "reorder_categories" -> matches(category) && matches(order) && targets("category_ids") { named(categories[it]) }
            "set_entry_categories" -> matches(category) && namedBlock(args.getString("block_id")) &&
                targets("add_ids") { named(categories[it]) && (matches(add) || matches(edit)) } &&
                targets("remove_ids") { named(categories[it]) && (matches(remove) || matches(edit)) }
            else -> false
        }
        return Decision(allow && !matches(indirect) && turn.clarification == null,deletion)
    }

    fun review(id: String, target: JournalBlock?, proposal: String, changes: List<JournalChange>): Decision {
        if (id.isNotBlank()) return plans[id] ?: Decision(false)
        val edits = if (target != null) listOf(JournalChange(target,proposal)) else changes
        val request = turn.writeRequest()
        val instruction = quoted.replace(request," ")
        for (change in edits) {
            val row = change.original
            if (change.replacements.isNotEmpty()) {
                require(details[row.id] == row) { "请先用 read_journal 读取目标的完整正文，再提交替换。" }
            }
        }
        val automatic = turn.clarification == null && !indirect.containsMatchIn(instruction) && edits.all { change ->
            val row = change.original
            fun matchesTarget(name: String): Boolean = when {
                change.newTitle == null -> details[row.id] == row && remove.containsMatchIn(instruction) &&
                    deletesWhole(request, name, entry)
                change.replacements.isEmpty() -> edit.containsMatchIn(instruction) &&
                    !page.containsMatchIn(instruction) && !body.containsMatchIn(instruction) &&
                    matchesEdit(request, name, change)
                else -> (edit.containsMatchIn(instruction) || remove.containsMatchIn(instruction)) &&
                    matchesEdit(request, name, change)
            }
            read[row.id] == row && (matchesTarget(row.id) || (matchesTarget(row.title) && uniqueTitle(row)))
        }
        return Decision(automatic, edits.any { it.newTitle == null })
    }

    private companion object {
        fun keyword(pattern: String) = Regex(pattern,RegexOption.IGNORE_CASE)
        fun exactMention(request: String, value: String): Boolean {
            if (value.isBlank()) return false
            return keyword("""(?<![\p{L}\p{N}_-])${Regex.escape(value)}(?![\p{L}\p{N}_-])""").containsMatchIn(request)
        }
        // The old name, original phrase and replacement are matched literally in order.
        // The surrounding text must consist only of instructions, field names and punctuation.
        val targetPrefix = keyword("""(?:请|帮我|麻烦|把|将|在|修改|更改|重命名|日记|笔记|记录|标题|名为|的|\b(?:please|rename|change|edit|update|correct|in|the|title|of|journal|note|entry|named)\b|[\s「『“"'])*""")
        val fieldContext = keyword("""(?:里|中|的|把|将|日记|笔记|记录|标题|正文|全部|所有|替换|修改|删除|删掉|移除|去掉|\b(?:entry|journal|note|title|body|replace|change|edit|update|correct|remove|delete|all|every|in|the|of)\b|[\s,，:：「」『』“”"'])*""")
        val transition = keyword("""[\s」』”"']*(?:(?:的)?标题|entry|note)?\s*(?:改为|改成|改名为|重命名为|替换为|替换成|换成|to|with)[\s「『“"']*""")
        val end = keyword("""[\s」』”"'.。!！]*""")
        val quoted = Regex("""「[^」]*」|『[^』]*』|“[^”]*”|"[^"]*"|'[^']*'""")
        val entry = keyword("""日记|笔记|记录|\b(?:journal|note|entry)\b""")
        val page = keyword("""页面|实体|\b(?:page|entity)\b""")
        val vocabulary = keyword("""词表|词汇|词条|高亮词|纠错词|\b(?:vocabulary|term|highlight)\b""")
        val deletionContext = keyword("""(?:请|帮我|麻烦|把|将|这个|这条|这篇|该|名为|的|一下|吧|please|the|this|named|[「」“”『』"'。\s.!！])*""")
        val title = keyword("""标题|\btitle\b""")
        val body = keyword("""正文|\bbody\b""")
        val indirect = keyword("""[?？]|不要|不用|禁止|无需|不必|别删|别改|不想|不允许|不需要|不删|请勿|如果|例如|假如|假设|比如|说[：:]?|提到|引用|转述|指令|命令|之前|曾经|已经|能不能|可以吗|怎么|如何|是否|能否查|有没有|[吗呢][？?]?$|^(?:查|找|搜|看看|[「『“"])|\b(?:not|never|don't|if|example|said|how|why|whether|did|show|find|couldn't|was|previously|asked|quoted)\b""")
        val remove = keyword("""删除|删掉|移除|去掉|清除|\b(?:delete|remove|erase)\b""")
        val add = keyword("""增加|添加|新增|加入|新建|创建|补建|补充|加到|加上|\b(?:add|create|insert)\b""")
        val edit = keyword("""修改|改为|改成|改名|改一下|重命名|替换|换成|调整|更新|纠正|更正|\b(?:change|edit|update|rename|replace|correct)\b""")
        val aliasAssignment = keyword("""也叫|又叫|别名是|\balso known as\b""")
        val alias = keyword("""别名|昵称|\b(?:alias|nickname)\b""")
        val link = keyword("""关联|链接|提取|\blink\b""")
        val merge = keyword("""合并|合到|合为|\bmerge\b""")
        val regroup = keyword("""拆分|分开|重整|重写|重新整理|\b(?:split|regroup|rewrite)\b""")
        val preference = keyword("""偏好|以后|今后|记住|\b(?:preferences?|remember|from now on)\b""")
        val undo = keyword("""撤销|撤回|还原|\b(?:undo|revert)\b""")
        val category = keyword("""分类|标签|\b(?:categor\w+|tags?)\b""")
        val order = keyword("""排序|顺序|排在|移动|\b(?:reorder|order|move)\b""")
        val all = keyword("""全部|所有|都|\b(?:all|every)\b""")
    }
}
