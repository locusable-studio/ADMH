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
import org.json.JSONArray
import org.json.JSONObject

internal class JournalProposal(val title: String, val detail: String, scope: ChangeScope,
    val apply: suspend (Context) -> Unit) {
    val changesSettings = scope.preference || scope.vocabulary.isNotEmpty() || scope.categories.isNotEmpty()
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

internal data class EditedText(val title: Boolean, val body: Boolean)

// Index the history entry, not the live block. Deleting and undoing a block must retain prior edits.
internal fun SQLiteDatabase.createJournalTextEdits() {
    execSQL("""CREATE TABLE journal_text_edit(
        block_id TEXT NOT NULL,change_id INTEGER NOT NULL REFERENCES journal_change(id) ON DELETE CASCADE,
        title INTEGER NOT NULL,body INTEGER NOT NULL,PRIMARY KEY(block_id,change_id)) WITHOUT ROWID""")
    // A large batch can have two snapshots that together exceed the Android cursor window.
    compileStatement("SELECT '[' || previous || ',' || applied || ']' FROM journal_change WHERE id=?").use { read ->
        rawQuery("""SELECT id FROM journal_change WHERE undone_at IS NULL
            AND instr(previous,'"block":')>0""",null).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getLong(0)
                read.bindLong(1,id)
                try {
                    val snapshots = JSONArray(read.simpleQueryForString())
                    indexTextEdits(id,snapshots.getJSONObject(0),snapshots.getJSONObject(1))
                } catch (_: org.json.JSONException) {
                    // An unreadable legacy undo record must not prevent opening the journal.
                }
            }
        }
    }
}

private fun SQLiteDatabase.indexTextEdits(change: Long, before: JSONObject, after: JSONObject) {
    val original = before.optJSONArray("block") ?: return
    val updated = after.getJSONArray("block")
    val byId = List(original.length(),original::getJSONArray).associateBy { it.getString(0) }
    for (i in 0 until updated.length()) {
        val row = updated.getJSONArray(i)
        if (row.getString(2) != "note") continue
        val id = row.getString(0)
        val old = byId[id] ?: continue
        val title = row.getString(3) != old.getString(3)
        val body = row.getString(4) != old.getString(4)
        if (title || body) execSQL("INSERT INTO journal_text_edit VALUES(?,?,?,?)",
            arrayOf<Any>(id,change,if (title) 1 else 0,if (body) 1 else 0))
    }
}

internal fun SQLiteDatabase.editedText(ids: List<String>): Map<String,EditedText> = buildMap {
    for (batch in ids.chunked(500)) {
        rawQuery("""SELECT e.block_id,max(e.title),max(e.body) FROM journal_text_edit e
            JOIN journal_change c ON c.id=e.change_id WHERE c.undone_at IS NULL
            AND e.block_id IN (${batch.joinToString(",") { "?" }}) GROUP BY e.block_id""",batch.toTypedArray()).use { c ->
            while (c.moveToNext()) put(c.getString(0),EditedText(c.getInt(1) != 0,c.getInt(2) != 0))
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

        fun read(db: SQLiteDatabase) = JSONArray().apply {
            for (batch in batches()) db.rawQuery("SELECT $columns FROM $name WHERE ${batch.filter} ORDER BY 1,2",
                batch.args.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val row = JSONArray()
                    for (i in 0 until c.columnCount) row.put(when (c.getType(i)) {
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
            add(Rows("page","id,name,updated_at","id=?",listOf(page)))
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
            add(Rows("page","id,name,description,updated_at","id IN ($p)",pages))
            add(Rows("page_alias","page_id,name,created_at","page_id IN ($p)",pages))
        }
        if (blocks.isNotEmpty()) {
            add(Rows("block",blockColumns,"id IN ($b)",blocks))
            add(Rows("block_source","block_id,memory_id","block_id IN ($b)",blocks))
            // Background links are derived. Recomputing them must not invalidate a pending edit or undo.
            add(Rows("block_reference","source,target","automatic=0 AND (source IN ($b) OR target IN ($b))",blocks + blocks))
            add(Rows("event_review","root_id,first_at,last_at,from_at,through_at","root_id IN ($b)",blocks))
        }
        val linked = (scope.blocks + scope.linkBlocks).sorted()
        if (pages.isNotEmpty() || linked.isNotEmpty()) {
            val filter = listOfNotNull(if (linked.isNotEmpty()) "block_id IN (${linked.joinToString(",") { "?" }})" else null,
                if (pages.isNotEmpty()) "page_id IN ($p)" else null).joinToString(" OR ")
            add(Rows("block_page","block_id,page_id,origin",filter,linked + pages))
        }
        val categories = scope.categories.sorted()
        val ids = (scope.categoryBlocks + scope.blocks).sorted()
        val filter = "id IN (${categories.joinToString(",") { "?" }})"
        if (categories.isNotEmpty())
            add(Rows("journal_category","id,name,description,icon,position",filter,categories))
        if (scope.categoryContents)
            add(Rows("block_category","block_id,category_id,origin","category_$filter",categories))
        else if (ids.isNotEmpty())
            add(Rows("block_category","block_id,category_id,origin",
                "block_id IN (${ids.joinToString(",") { "?" }})",ids))
        if (scope.chatIds.isNotEmpty()) {
            val messages = scope.chatIds.sorted()
            add(Rows("journal_chat","id,links","id IN (${messages.joinToString(",") { "?" }})",messages))
        }
        if (scope.preference) add(Rows("conversation_memory","id,text,revision","id=1",emptyList()))
    }

    private fun snapshot(context: Context, db: SQLiteDatabase, scope: ChangeScope): JSONObject {
        val data = JSONObject()
        for (table in tables(scope)) data.put(table.name, table.read(db))
        if (scope.blocks.isNotEmpty()) {
            val ids = scope.blocks.sorted()
            data.put("children", Rows("block","id,parent_id","parent_id IN (${ids.joinToString(",") { "?" }})",ids).read(db))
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
        val before = snapshot(context,db,scope)
        val result = change()
        val after = snapshot(context,db,scope)
        val previous = before.toString()
        val applied = after.toString()
        if (previous != applied) {
            val id = db.insertOrThrow("journal_change",null,ContentValues().apply {
                put("created_at",System.currentTimeMillis())
                put("label",label)
                put("scope",scope.encode())
                put("previous",previous)
                put("applied",applied)
                put("dangerous",if (dangerous) 1 else 0)
            })
            if (scope.blocks.isNotEmpty()) db.indexTextEdits(id,before,after)
        }
        return result
    }

    suspend fun propose(context: Context, title: String, detail: String, scope: ChangeScope, dangerous: Boolean,
        verify: (SQLiteDatabase) -> Unit, change: SQLiteDatabase.(Context) -> Unit): JournalProposal {
        val expected = SessionStore.readSnapshot(context) {
            verify(it)
            snapshot(context,it,scope).toString()
        }
        return JournalProposal(title,detail,scope) { app ->
            write(app,scope) {
                check(snapshot(app,this,scope).toString() == expected) { "内容已变化，请重新核对" }
                verify(this)
                record(app,this,scope,title,dangerous) { change(app) }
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
    }

    fun list(db: SQLiteDatabase, offset: Int): List<ChangeRecord> = db.rawQuery(
        "SELECT id,created_at,label,undone_at,dangerous,scope FROM journal_change ORDER BY id DESC LIMIT 11 OFFSET ?",
        arrayOf(offset.toString())).use { c ->
        buildList { while (c.moveToNext()) add(ChangeRecord(c.getLong(0),c.getLong(1),c.getString(2),!c.isNull(3),
            c.getInt(4)!=0,ChangeScope.decode(c.getString(5)))) }
    }

    fun undo(record: ChangeRecord, title: String) = JournalProposal(title,record.label,record.scope) { context ->
        write(context,record.scope) {
            rawQuery("SELECT scope,previous,applied,dangerous FROM journal_change WHERE id=? AND undone_at IS NULL",
                arrayOf(record.id.toString())).use { c ->
                check(c.moveToFirst())
                val scope = ChangeScope.decode(c.getString(0))
                check((c.getInt(3) != 0) == record.dangerous)
                check(scope == record.scope && snapshot(context,this,scope).toString() == c.getString(2)) { "已有后续更改，无法直接撤销" }
                restore(context,this,scope,JSONObject(c.getString(1)))
                execSQL("UPDATE journal_change SET undone_at=? WHERE id=?",arrayOf(System.currentTimeMillis(),record.id))
            }
        }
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
            val rows = previous.getJSONArray(table.name)
            if (scope.renameNames.isNotEmpty() && table.name == "page") {
                val old = rows.getJSONArray(0)
                execSQL("UPDATE page SET name=?,updated_at=? WHERE id=?",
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
                "block", "page", "journal_category" -> " ON CONFLICT(id) DO UPDATE SET $updates"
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
                execSQL(sql,args)
            }
        }
        for ((id,parent) in parents) if (parent != null) execSQL("UPDATE block SET parent_id=? WHERE id=?",arrayOf(parent,id))
        for (id in scope.blocks - parents.keys) delete("block","id=?",arrayOf(id))
        if (scope.categories.isNotEmpty()) {
            val rows = previous.getJSONArray("journal_category")
            val keep = List(rows.length()) { rows.getJSONArray(it).getString(0) }.toSet()
            for (id in scope.categories - keep) delete("journal_category","id=?",arrayOf(id))
        }
        if (scope.pages.isNotEmpty()) {
            val pages = previous.getJSONArray("page")
            val keep = List(pages.length()) { pages.getJSONArray(it).getString(0) }.toSet()
            for (id in scope.pages - keep) delete("page","id=?",arrayOf(id))
        }
        for (day in days) invalidateSummary(day)
    }
}
