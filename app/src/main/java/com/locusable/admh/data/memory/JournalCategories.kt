package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import java.util.UUID

internal fun SQLiteDatabase.createJournalCategories() {
    execSQL("""CREATE TABLE journal_category(id TEXT PRIMARY KEY NOT NULL,
        name TEXT NOT NULL COLLATE NOCASE UNIQUE,description TEXT NOT NULL,icon TEXT NOT NULL,position INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE block_category(block_id TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        category_id TEXT NOT NULL REFERENCES journal_category(id) ON DELETE CASCADE,
        origin TEXT NOT NULL CHECK(origin IN ('agent','confirmed','excluded')),PRIMARY KEY(block_id,category_id))""")
    execSQL("CREATE INDEX category_blocks ON block_category(category_id,block_id)")
    execSQL("INSERT INTO journal_category(id,name,description,icon,position) VALUES('items',?,?,'box',0)",
        arrayOf(appText(R.string.cat_items),appText(R.string.cat_items_description)))
}

internal data class JournalCategory(val id: String, val name: String, val description: String, val icon: String)

internal object JournalCategories {
    fun list(db: SQLiteDatabase): List<JournalCategory> =
        db.rawQuery("SELECT record_key,name,description,icon FROM journal_category ORDER BY position,rowid",null).use { c ->
            buildList { while (c.moveToNext()) add(JournalCategory(c.getString(0),c.getString(1),c.getString(2),c.getString(3))) }
        }

    fun links(db: SQLiteDatabase, ids: Collection<String>): Map<String,Map<String,String>> {
        val result = mutableMapOf<String,MutableMap<String,String>>()
        for (batch in ids.chunked(500)) {
            db.rawQuery("""SELECT block_id,category_id,origin FROM block_category
                WHERE block_id IN (${batch.joinToString(",") { "?" }})""",batch.toTypedArray()).use { c ->
                while (c.moveToNext()) result.getOrPut(c.getString(0)) { mutableMapOf() }[c.getString(1)] = c.getString(2)
            }
        }
        return result
    }

    private fun verify(db: SQLiteDatabase, expected: List<JournalCategory>) {
        require(list(db) == expected) { "分类已变化，请重新查看" }
    }

    suspend fun save(context: Context, expected: List<JournalCategory>, old: JournalCategory?,
        name: String, description: String, icon: String): JournalProposal {
        val title = name.trim()
        val rule = description.trim()
        require(title.length in 1..40 && title.none(Char::isISOControl) && rule.length in 1..500)
        require(!title.equals("待办",true) && !title.equals("Tasks",true) && !title.equals("To-do",true) && !title.equals("todo",true) &&
            !title.equals(appText(R.string.j_todo),true)) {
            "分类名称重复或属于固定待办"
        }
        require(old == null || old in expected)
        val symbol = CategoryIcons.byKey(icon)
        val id = old?.id ?: UUID.randomUUID().toString()
        val label = appText(if (old == null) R.string.cat_create else R.string.cat_edit) + " · " + title
        val detail = listOfNotNull(old?.name?.takeIf { it != title }?.let { "$it → $title" },
            appText(symbol.label),rule).joinToString("\n")
        return JournalHistory.propose(context,label,detail,ChangeScope(categories=setOf(id),categoryContents=old==null),
            false,{ db ->
                val current = list(db)
                require(if (old == null) current == expected else old in current) { "分类已变化，请重新查看" }
                require(current.none { it.id != id && it.name.equals(title,true) }) { "分类名称重复" }
            }) {
            if (old == null) execSQL("""INSERT INTO journal_category(record_key,name,description,icon,position)
                SELECT ?,?,?,?,coalesce(max(position),-1)+1 FROM journal_category""",arrayOf(id,title,rule,icon))
            else execSQL("UPDATE journal_category SET name=?,description=?,icon=? WHERE record_key=?",arrayOf(title,rule,icon,id))
        }
    }

    suspend fun delete(context: Context, expected: List<JournalCategory>, category: JournalCategory): JournalProposal {
        require(category in expected)
        return JournalHistory.propose(context,appText(R.string.cat_delete_named,category.name),
            appText(R.string.cat_keep_entries),ChangeScope(categories=setOf(category.id),categoryContents=true),true,
            { verify(it,expected) }) {
            check(delete("journal_category","record_key=?",arrayOf(category.id))==1)
        }
    }

    suspend fun reorder(context: Context, expected: List<JournalCategory>, ids: List<String>): JournalProposal {
        require(ids.size==expected.size && ids.toSet()==expected.map { it.id }.toSet())
        val names = expected.associate { it.id to it.name }
        return JournalHistory.propose(context,appText(R.string.cat_order),ids.joinToString(" → ",transform=names::getValue),
            ChangeScope(categories=ids.toSet()),false,{ verify(it,expected) }) {
            for ((index,id) in ids.withIndex()) execSQL("UPDATE journal_category SET position=? WHERE record_key=?",arrayOf<Any>(index,id))
        }
    }

    suspend fun adjust(context: Context, expected: List<JournalCategory>, block: JournalBlock,
        before: Map<String,String>, chosen: Set<String>): JournalProposal {
        val current = before.filterValues { it!="excluded" }.keys
        val add = chosen-current
        val remove = current-chosen
        require(expected.map { it.id }.containsAll(chosen))
        val lines = expected.mapNotNull { when (it.id) {
            in add -> "+ "+it.name
            in remove -> "− "+it.name
            else -> null
        } }
        require(lines.isNotEmpty()) { "分类未变化" }
        return JournalHistory.propose(context,appText(R.string.cat_assign)+" · "+block.title,lines.joinToString("\n"),
            ChangeScope(categoryBlocks=setOf(block.id)),false,{ db ->
                verify(db,expected)
                require(JournalStore.blocks(db,id=block.id).singleOrNull()==block &&
                    links(db,listOf(block.id))[block.id].orEmpty()==before) { "请重新读取日记及其分类" }
            }) {
            for (id in add+remove) execSQL("""INSERT INTO block_category(block_id,category_id,origin) VALUES(?,?,?)
                ON CONFLICT(block_id,category_id) DO UPDATE SET origin=excluded.origin""",
                arrayOf(block.id,id,if (id in add) "confirmed" else "excluded"))
        }
    }
}

internal fun SQLiteDatabase.moveCategories(old: String, keep: String, includeAutomatic: Boolean = true) {
    execSQL("""INSERT INTO block_category(block_id,category_id,origin) SELECT ?,category_id,origin FROM block_category
        WHERE block_id=? AND (origin!='agent' OR ?=1)
        ON CONFLICT(block_id,category_id) DO UPDATE SET origin=excluded.origin
        WHERE block_category.origin='agent' AND excluded.origin!='agent'""",
        arrayOf<Any>(keep,old,if (includeAutomatic) 1 else 0))
}
