package com.locusable.admh.application.memory

import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.*
import com.locusable.admh.tools.JsonSchema
import com.locusable.admh.tools.ToolDefinition
import org.json.JSONObject
import java.util.UUID

internal fun JournalBlock.entryType() = when {
    kind == "todo" -> "todo"
    parent != null -> "subtopic"
    else -> "journal"
}

internal fun entryTools(details: Map<String,JournalBlock>,
    plan: (JSONObject,String,suspend (JSONObject) -> JournalProposal?) -> ToolDefinition<JSONObject>
): Map<String,ToolDefinition<JSONObject>> = buildMap {
    val id = JsonSchema.string().put("minLength",1)
    val title = JsonSchema.string().put("minLength",1).put("maxLength",4000)
    val body = JsonSchema.string().put("maxLength",4000)
    val replacement = JsonSchema.obj("field" to JsonSchema.string("title","body"),
        "before" to JsonSchema.string().put("minLength",1).put("maxLength",4000), "after" to body,
        "all" to JSONObject().put("type","boolean"),required=listOf("field","before","after"))
    fun target(args: JSONObject, type: String): JournalBlock {
        val row = requireNotNull(details[args.getString("block_id")]) { "请先读取目标详情" }
        require(row.entryType() == type) { "记录类型不符，请使用对应类型的工具" }
        return row
    }
    for (type in listOf("journal","todo","subtopic")) {
        val create = "create_$type"
        val update = "update_$type"
        val delete = "delete_$type"
        val fields = mutableListOf("title" to title, "body" to body)
        if (type != "journal") fields.add("parent_id" to id)
        put(create,plan(JsonSchema.obj(*fields.toTypedArray(),
            required=if (type == "subtopic") listOf("title","parent_id") else listOf("title")),
            JournalToolRegistry.directory.getValue(create) + "。指定 parent_id 时须先读取主事件详情。") { args ->
            val parent = if (!args.has("parent_id")) null else {
                val root = requireNotNull(details[args.getString("parent_id")]) { "请先读取主事件详情" }
                require(root.entryType() == "journal") { "只能挂在顶层日记下" }
                root
            }
            require(type != "subtopic" || parent != null)
            val text = args.getString("title").trim()
            require(text.isNotBlank())
            val content = args.optString("body").trim()
            val draft = EntryDraft(text,content,if (type == "todo") "todo" else "note")
            val key = UUID.randomUUID().toString()
            val label = appText(when (type) {
                "todo" -> R.string.j_create_todo
                "subtopic" -> R.string.j_create_subtopic
                else -> R.string.j_add_one
            },text)
            val detail = listOfNotNull(parent?.title,content.takeIf { it.isNotEmpty() }).joinToString("\n")
            val note = if (type == "journal") listOf(text,content).filter(String::isNotEmpty).joinToString("\n") else null
            JournalProposal(label,detail,key,note) { context,receipt ->
                JournalStore.saveBlock(context,null,parent?.at ?: System.currentTimeMillis(),draft,parent?.id,
                    historyLabel=label,newId=key,expectedParent=parent) { receipt() }
            }
        })
        val edits = mutableListOf("block_id" to id, "title" to title, "body" to body,
            "replacements" to JsonSchema.array(replacement).put("minItems",1))
        if (type == "todo") edits.add("done" to JSONObject().put("type","boolean"))
        put(update,plan(JsonSchema.obj(*edits.toTypedArray(),required=listOf("block_id")),
            JournalToolRegistry.directory.getValue(update) + "。先读详情，只传变化字段。局部替换用 replacements。") { args ->
            val old = target(args,type)
            entryUpdate(old,args).proposal()
        })
        put(delete,plan(JsonSchema.obj("block_id" to id),JournalToolRegistry.directory.getValue(delete)) { args ->
            JournalChange(target(args,type),null).proposal()
        })
    }
}

internal fun entryUpdate(old: JournalBlock, args: JSONObject): JournalChange {
    val done = if (args.has("done")) args.getBoolean("done") else null
    val pieces = args.optJSONArray("replacements")
    return if (pieces == null) {
        JournalChange.update(old,if (args.has("title")) args.getString("title").trim() else old.title,
            args.optString("body",old.body),done)
    } else {
        require(!args.has("title") && !args.has("body")) { "局部替换与整段修改不能混用" }
        JournalChange.replace(old,List(pieces.length()) { i ->
            val item = pieces.getJSONObject(i)
            JournalReplacement(item.getString("field"),item.getString("before"),item.getString("after"),item.optBoolean("all"))
        }, done)
    }
}

internal fun JournalChange.proposal(): JournalProposal {
    val title = original.title.take(60)
    val label = when {
        newTitle == null -> appText(R.string.j_remove_entry) + " · " + title
        done != null && done != original.done -> appText(if (done) R.string.j_task_mark else R.string.j_task_reopen, title)
        newTitle != original.title && newBody == original.body && replacements.isEmpty() ->
            appText(R.string.j_change_one, title + " → " + newTitle.take(60))
        else -> appText(R.string.j_update_entry, title)
    }
    val detail = buildList {
        if (replacements.isEmpty()) {
            if (newTitle != null && newTitle != original.title) add(original.title + " → " + newTitle)
            if (newBody != original.body) add(original.body + " → " + newBody.ifEmpty { appText(R.string.j_clear_text) })
        }
    }.joinToString("\n")
    return JournalProposal(label,detail,original.id.takeIf { newTitle != null },change=this) { context,receipt ->
        JournalStore.applyChange(context,this,label,receipt)
    }
}
