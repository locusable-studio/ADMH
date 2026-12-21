package com.locusable.admh.data.memory

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.JournalStore.invalidateSummary
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.CustomVocabulary
import com.locusable.admh.data.settings.HighlightVocabulary
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

internal class JournalProposal(val title: String, val detail: String,
    private val commit: suspend (Context, SQLiteDatabase.() -> Unit) -> Unit) {
    suspend fun apply(context: Context, onCommit: SQLiteDatabase.() -> Unit = {}) = commit(context,onCommit)
}
internal data class ChangeRecord(val id: Long, val at: Long, val label: String, val undone: Boolean,
    val dangerous: Boolean, val scope: ChangeScope)

internal data class ChangeScope(
    val blocks: Set<String> = emptySet(), val pages: Set<String> = emptySet(), val preference: Boolean = false,
    val vocabulary: String = "", val words: Set<String> = emptySet(), val linkBlocks: Set<String> = emptySet(),
    val aliasOwner: String = "", val aliasName: String = "", val renameNames: Set<String> = emptySet(),
    val categories: Set<String> = emptySet(), val categoryContents: Boolean = false,
    val categoryBlocks: Set<String> = emptySet(), val chatIds: Set<String> = emptySet(),
) {
    fun encode() = JSONObject().put("blocks",JSONArray(blocks)).put("pages",JSONArray(pages))
        .put("preference",preference).put("vocabulary",vocabulary).put("words",JSONArray(words))
        .put("link_blocks",JSONArray(linkBlocks)).put("alias_owner",aliasOwner).put("alias_name",aliasName)
        .put("rename_names",JSONArray(renameNames)).put("categories",JSONArray(categories))
        .put("category_contents",categoryContents).put("category_blocks",JSONArray(categoryBlocks))
        .put("chat_ids",JSONArray(chatIds)).toString()

    companion object {
        fun decode(value: String): ChangeScope {
            val json = JSONObject(value)
            fun ids(key: String) = json.getJSONArray(key).let { a -> List(a.length(),a::getString).toSet() }
            return ChangeScope(ids("blocks"),ids("pages"),json.getBoolean("preference"),json.getString("vocabulary"),
                ids("words"),ids("link_blocks"),json.optString("alias_owner"),json.optString("alias_name"),
                if (json.has("rename_names")) ids("rename_names") else emptySet(),
                ids("categories"),json.getBoolean("category_contents"),ids("category_blocks"),
                if (json.has("chat_ids")) ids("chat_ids") else emptySet())
        }
    }
}

internal object JournalHistory {
    private data class Rows(val name: String, val columns: String, val filter: String, val args: List<String>) {
        fun batches(): List<Rows> {
            if (name !in listOf("block_category","journal_chat") || args.size <= 500) return listOf(this)
            return args.chunked(500).map { batch ->
                copy(filter = filter.substringBefore('(') + "(${batch.joinToString(",") { "?" }})", args = batch)
            }
        }

        fun read(db: SQLiteDatabase, numbers: JSONObject? = null) = JSONArray().apply {
            val fields = if (numbers == null) columns else "$columns,ID"
            for (batch in batches()) db.rawQuery("SELECT $fields FROM $name WHERE ${batch.filter} ORDER BY 1,2",
                batch.args.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val row = JSONArray()
                    numbers?.put(c.getString(0),c.getLong(c.columnCount-1))
                    val end = if (numbers == null) c.columnCount else c.columnCount-1
                    for (i in 0 until end) row.put(when (c.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        else -> c.getString(i)
                    })
                    put(row)
                }
            }
        }
    }

    private fun tables(scope: ChangeScope) = buildList {
        if (scope.renameNames.isNotEmpty()) {
            val page = scope.pages.single()
            val names = scope.renameNames.sorted()
            add(Rows("page","record_key,name,updated_at","record_key=?",listOf(page)))
            add(Rows("page_alias","page_id,name,created_at",
                "page_id=? AND name IN (${names.joinToString(",") { "?" }})",listOf(page) + names))
            return@buildList
        }
        if (scope.aliasOwner.isNotEmpty()) {
            add(Rows("page_alias","page_id,name,created_at","page_id=? AND name=?",listOf(scope.aliasOwner,scope.aliasName)))
            return@buildList
        }
        val blocks = scope.blocks.sorted()
        val pages = scope.pages.sorted()
        val b = blocks.joinToString(",") { "?" }
        val p = pages.joinToString(",") { "?" }
        if (pages.isNotEmpty()) {
            add(Rows("page","record_key,name,description,updated_at","record_key IN ($p)",pages))
            add(Rows("page_alias","page_id,name,created_at","page_id IN ($p)",pages))
        }
        if (blocks.isNotEmpty()) {
            add(Rows("block",blockColumns,"record_key IN ($b)",blocks))
            add(Rows("block_source","block_id,memory_id","block_id IN ($b)",blocks))
            add(Rows("journal_aspect","block_id,name,revision","block_id IN ($b)",blocks))
            add(Rows("journal_fact","block_id,at,content,action,evidence","block_id IN ($b)",blocks))
            // Background links are derived. Recomputing them must not invalidate a pending edit or undo.
            add(Rows("block_reference","source,target","automatic=0 AND (source IN ($b) OR target IN ($b))",blocks + blocks))
        }
        val linked = (scope.blocks + scope.linkBlocks).sorted()
        if (pages.isNotEmpty() || linked.isNotEmpty()) {
            val filter = listOfNotNull(if (linked.isNotEmpty()) "block_id IN (${linked.joinToString(",") { "?" }})" else null,
                if (pages.isNotEmpty()) "page_id IN ($p)" else null).joinToString(" OR ")
            add(Rows("block_page","block_id,page_id,origin",filter,linked + pages))
        }
        val categories = scope.categories.sorted()
        val ids = (scope.categoryBlocks + scope.blocks).sorted()
        val filter = "IN (${categories.joinToString(",") { "?" }})"
        if (categories.isNotEmpty())
            add(Rows("journal_category","record_key,name,description,icon,position","record_key $filter",categories))
        if (scope.categoryContents)
            add(Rows("block_category","block_id,category_id,origin","category_id $filter",categories))
        else if (ids.isNotEmpty())
            add(Rows("block_category","block_id,category_id,origin",
                "block_id IN (${ids.joinToString(",") { "?" }})",ids))
        if (scope.chatIds.isNotEmpty()) {
            val messages = scope.chatIds.sorted()
            add(Rows("journal_chat","id,links","id IN (${messages.joinToString(",") { "?" }})",messages))
        }
        if (scope.preference) add(Rows("conversation_memory","id,text,revision","id=1",emptyList()))
    }

    private val numbered = setOf("block","page","journal_category")

    private fun snapshot(context: Context, db: SQLiteDatabase, scope: ChangeScope, numbers: JSONObject? = null): JSONObject {
        val data = JSONObject()
        for (table in tables(scope)) {
            val ids = if (numbers != null && table.name in numbered) JSONObject() else null
            val rows = table.read(db,ids)
            if (ids != null) numbers?.put(table.name,ids)
            if (rows.length()==0 && table.name in setOf("journal_aspect","journal_fact")) continue
            data.put(table.name,rows)
        }
        if (scope.blocks.isNotEmpty()) {
            val ids = scope.blocks.sorted()
            data.put("children", Rows("block","record_key,parent_id","parent_id IN (${ids.joinToString(",") { "?" }})",ids).read(db))
        }
        if (scope.vocabulary.isNotBlank()) {
            val entries = vocabulary(context,scope.vocabulary)
            val terms = JSONObject()
            for (word in scope.words.sorted()) terms.put(word, entries[word] ?: JSONObject.NULL)
            data.put("terms",terms)
        }
        return data
    }

    fun vocabulary(context: Context, name: String): Map<String,String> = when (name) {
        "custom" -> CustomVocabulary.load(context).associateWith { "" }
        "highlight" -> HighlightVocabulary.load(context)
        else -> error("Unknown vocabulary")
    }

    fun saveWords(context: Context, name: String, entries: Map<String,String>) {
        require(CustomVocabulary.fits(entries.keys) && entries.keys.all(CustomVocabulary::validTerm))
        check(if (name == "custom") CustomVocabulary.save(context, entries.keys) else HighlightVocabulary.save(context, entries))
    }

    fun <T> record(context: Context, db: SQLiteDatabase, scope: ChangeScope, label: String, dangerous: Boolean,
        change: () -> T): T {
        check(db.inTransaction())
        val numbers = JSONObject()
        val before = snapshot(context,db,scope,numbers)
        val creationTimes = JSONObject()
        if (scope.renameNames.isEmpty()) for (key in scope.pages) {
            db.rawQuery("SELECT created_at FROM page WHERE record_key=?",arrayOf(key)).use {
                if (it.moveToFirst() && !it.isNull(0)) creationTimes.put(key,it.getLong(0))
            }
        }
        val result = change()
        val after = snapshot(context,db,scope)
        val applied = after.toString()
        if (before.toString() != applied) {
            // Only deleted rows need explicit sequence restoration. Keep the comparable
            // snapshot format unchanged for undo records saved before the upgrade.
            for (table in numbered) {
                val mapping = numbers.optJSONObject(table) ?: continue
                val remaining = after.getJSONArray(table)
                for (i in 0 until remaining.length()) mapping.remove(remaining.getJSONArray(i).getString(0))
                if (mapping.length() > 0) before.put("${table}_seq",mapping)
            }
            if (creationTimes.length() > 0) before.put("page_created_at",creationTimes)
            db.insertOrThrow("journal_change",null,ContentValues().apply {
                put("created_at",System.currentTimeMillis())
                put("label",label)
                put("scope",scope.encode())
                put("previous",before.toString())
                put("applied",applied)
                put("dangerous",if (dangerous) 1 else 0)
            })
        }
        return result
    }

    suspend fun propose(context: Context, title: String, detail: String, scope: ChangeScope, dangerous: Boolean,
        verify: (SQLiteDatabase) -> Unit, change: SQLiteDatabase.(Context) -> Unit): JournalProposal {
        val expected = SessionStore.readSnapshot(context) {
            verify(it)
            snapshot(context,it,scope).toString()
        }
        return JournalProposal(title,detail) { app, onCommit ->
            write(app,scope) {
                check(snapshot(app,this,scope).toString() == expected) { "内容已变化，请重新核对" }
                verify(this)
                record(app,this,scope,title,dangerous) { change(app) }
                onCommit()
            }
        }
    }

    private suspend fun write(context: Context, scope: ChangeScope, change: SQLiteDatabase.() -> Unit) {
        val name = scope.vocabulary
        if (name.isEmpty()) return JournalStore.write(context, index = !scope.preference, action = change)
        // Vocabulary uses a separate atomic preferences file. Compensate if the SQLite commit fails.
        SessionStore.locked(context) { db ->
            val lock: Any = if (name == "highlight") HighlightVocabulary else CustomVocabulary
            synchronized(lock) {
                val before = vocabulary(context,name)
                try { db.inTransaction(change) }
                catch (error: Exception) {
                    if (vocabulary(context,name) != before) saveWords(context,name,before)
                    throw error
                }
            }
        }
        JournalStore.changes.update { it + 1 }
    }

    fun stamp(db: SQLiteDatabase): String =
        db.rawQuery("SELECT max(id),count(undone_at) FROM journal_change", null).use {
            it.moveToFirst()
            "${it.getLong(0)}/${it.getLong(1)}"
        }

    fun list(db: SQLiteDatabase, offset: Int): List<ChangeRecord> = db.rawQuery(
        "SELECT id,created_at,label,undone_at,dangerous,scope FROM journal_change ORDER BY id DESC LIMIT 11 OFFSET ?",
        arrayOf(offset.toString())).use { c ->
        buildList { while (c.moveToNext()) add(ChangeRecord(c.getLong(0),c.getLong(1),c.getString(2),!c.isNull(3),
            c.getInt(4)!=0,ChangeScope.decode(c.getString(5)))) }
    }

    fun undo(record: ChangeRecord, title: String) = JournalProposal(title,record.label) { context, onCommit ->
        write(context,record.scope) {
            rawQuery("SELECT scope,previous,applied,dangerous FROM journal_change WHERE id=? AND undone_at IS NULL",
                arrayOf(record.id.toString())).use { c ->
                check(c.moveToFirst())
                val scope = ChangeScope.decode(c.getString(0))
                check((c.getInt(3) != 0) == record.dangerous)
                val previous = JSONObject(c.getString(1))
                val applied = c.getString(2)
                val current = snapshot(context,this,scope).toString()
                check(scope == record.scope && (current == applied ||
                    keepNewParent(scope,previous,JSONObject(applied),current))) { "已有后续更改，无法直接撤销" }
                restore(context,this,scope,previous)
                execSQL("UPDATE journal_change SET undone_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),record.id))
                onCommit()
            }
        }
    }

    // A standalone note may have gained a parent after a text edit. All other snapshot fields must still match.
    private fun keepNewParent(scope: ChangeScope, previous: JSONObject, applied: JSONObject, current: String): Boolean {
        if (scope.blocks.size != 1 || scope != ChangeScope(blocks=scope.blocks)) return false
        val before = previous.optJSONArray("block")?.optJSONArray(0) ?: return false
        val after = applied.optJSONArray("block")?.optJSONArray(0) ?: return false
        val row = JSONObject(current).optJSONArray("block")?.optJSONArray(0) ?: return false
        val fields = blockColumns.split(',')
        val parent = fields.indexOf("parent_id")
        val revision = fields.indexOf("revision")
        if (before.getString(fields.indexOf("kind")) != "note" || !before.isNull(parent) ||
            !after.isNull(parent) || row.isNull(parent)) return false
        if (before.getString(fields.indexOf("title")) == after.getString(fields.indexOf("title")) &&
            before.getString(fields.indexOf("body")) == after.getString(fields.indexOf("body"))) return false
        for (item in listOf(before,after)) {
            item.put(parent,row.getString(parent))
            item.put(revision,item.getLong(revision) + 1)
        }
        return applied.toString() == current
    }

    private fun restore(context: Context, db: SQLiteDatabase, scope: ChangeScope, previous: JSONObject) = with(db) {
        if (scope.vocabulary.isNotEmpty()) {
            val next = vocabulary(context,scope.vocabulary).toMutableMap()
            val terms = previous.getJSONObject("terms")
            for (word in scope.words) if (terms.isNull(word)) next.remove(word) else next[word] = terms.getString(word)
            saveWords(context,scope.vocabulary,next)
            return@with
        }
        val tables = tables(scope)
        if (scope.pages.isNotEmpty() || scope.aliasOwner.isNotEmpty()) {
            val names = buildSet {
                for (table in listOf("page","page_alias")) {
                    val rows = previous.optJSONArray(table) ?: continue
                    for (i in 0 until rows.length()) add(rows.getJSONArray(i).getString(1))
                }
            }
            val current = JournalStore.pages(db,true)
            if (scope.aliasOwner.isNotEmpty()) require(current.any { it.id == scope.aliasOwner }) { "实体已删除" }
            require(current.none { page ->
                page.id !in scope.pages && (page.aliases + page.name).any { word -> names.any { it.equals(word,true) } }
            }) { "原名称或别名已被其他实体占用" }
        }
        val days = scope.blocks.mapNotNull { JournalStore.blocks(db,id=it).singleOrNull()?.at }.toMutableSet()
        for (table in tables.asReversed()) {
            if (table.name !in listOf("block","page","conversation_memory","journal_category","journal_chat"))
                for (batch in table.batches()) delete(table.name,batch.filter,batch.args.toTypedArray())
        }
        val parents = mutableMapOf<String,String?>()
        for (table in tables) {
            val rows = previous.optJSONArray(table.name) ?: if (table.name in setOf("journal_aspect","journal_fact"))
                continue else error("Missing history table")
            if (scope.renameNames.isNotEmpty() && table.name == "page") {
                val old = rows.getJSONArray(0)
                execSQL("UPDATE page SET name=?,updated_at=? WHERE record_key=?",
                    arrayOf<Any>(old.getString(1),old.getLong(2),old.getString(0)))
                continue
            }
            if (table.name == "journal_chat") {
                for (i in 0 until rows.length()) {
                    val row = rows.getJSONArray(i)
                    execSQL("UPDATE journal_chat SET links=? WHERE id=?",arrayOf<Any>(row.getString(1),row.getLong(0)))
                }
                continue
            }
            if (table.name == "conversation_memory") {
                val old = if (rows.length()==0) "" else rows.getJSONArray(0).getString(1)
                execSQL("UPDATE conversation_memory SET text=?,revision=revision+1 WHERE id=1",arrayOf(old))
                continue
            }
            val fields = table.columns.split(',')
            val updates = fields.drop(1).joinToString(",") { "$it=excluded.$it" }
            val conflict = when (table.name) {
                "block", "page", "journal_category" -> " ON CONFLICT(record_key) DO UPDATE SET $updates"
                "block_reference" -> " ON CONFLICT(source,target) DO UPDATE SET automatic=0"
                else -> ""
            }
            val sql = "INSERT INTO ${table.name}(${table.columns}) VALUES(${fields.joinToString(",") { "?" }})$conflict"
            for (i in 0 until rows.length()) {
                val row = rows.getJSONArray(i)
                val args = Array<Any?>(fields.size) { if (row.isNull(it)) null else row.get(it) }
                if (table.name == "block") {
                    check(row.getString(2) in journalKinds) { "无法恢复已停用的记录类型" }
                    parents[row.getString(0)] = args[5] as String?
                    days.add(row.getLong(1))
                    args[5] = null
                }
                val numbers = previous.optJSONObject("${table.name}_seq")
                if (table.name in numbered && numbers?.has(row.getString(0)) == true) {
                    val marks = fields.joinToString(",") { "?" }
                    execSQL("INSERT INTO ${table.name}(${table.columns},ID) VALUES($marks,?)",
                        args + numbers.getLong(row.getString(0)))
                } else execSQL(sql,args)
                if (table.name == "page") previous.optJSONObject("page_created_at")?.let { dates ->
                    val key = row.getString(0)
                    if (dates.has(key)) execSQL("UPDATE page SET created_at=? WHERE record_key=? AND created_at IS NULL",
                        arrayOf<Any>(dates.getLong(key),key))
                }
            }
        }
        for ((id,parent) in parents) if (parent != null) execSQL("UPDATE block SET parent_id=? WHERE record_key=?",arrayOf(parent,id))
        for (id in scope.blocks - parents.keys) delete("block","record_key=?",arrayOf(id))
        if (scope.categories.isNotEmpty()) {
            val rows = previous.getJSONArray("journal_category")
            val keep = List(rows.length()) { rows.getJSONArray(it).getString(0) }.toSet()
            for (id in scope.categories - keep) delete("journal_category","record_key=?",arrayOf(id))
        }
        if (scope.pages.isNotEmpty()) {
            val pages = previous.getJSONArray("page")
            val keep = List(pages.length()) { pages.getJSONArray(it).getString(0) }.toSet()
            for (id in scope.pages - keep) delete("page","record_key=?",arrayOf(id))
        }
        for (day in days) invalidateSummary(day)
    }
}
