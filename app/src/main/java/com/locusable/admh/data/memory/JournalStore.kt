package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryDay
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class JournalPage(val id: String, val name: String, val description: String, val count: Int = 0)
internal data class JournalBlock(
    val id: String, val at: Long, val kind: String, val title: String, val body: String,
    val parent: String?, val pages: Set<String>, val done: Boolean, val revision: Int,
    val value: String = "", val unit: String = "",
)
internal data class EntryDraft(
    val title: String, val body: String = "", val kind: String = "note",
    val pages: Set<String> = emptySet(), val sources: Set<String> = emptySet(), val parentIndex: Int = -1,
    val value: String = "", val unit: String = "",
    val newPages: Set<String> = emptySet(),
) {
    fun validDetails(): Boolean = when (kind) {
        "item" -> value.isNotBlank() && value.length <= 300 && unit.isEmpty()
        "ledger", "measurement" -> unit.isNotBlank() && unit.length <= 24 &&
            value.matches(Regex("""-?[0-9]{1,18}([.][0-9]{1,10})?""")) &&
            (kind != "ledger" || value.toBigDecimal().signum() != 0)
        else -> value.isEmpty() && unit.isEmpty()
    }
}

internal data class JournalChange(val original: JournalBlock, val newTitle: String?)
internal data class JournalMessage(val id: Long, val user: Boolean, val text: String, val links: List<String>,
    val steps: List<String>, val at: Long)
internal val journalKinds = listOf("note","todo","ledger","item","measurement")

internal fun SQLiteDatabase.createJournal() {
    execSQL("""CREATE TABLE page(id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL COLLATE NOCASE UNIQUE,
        description TEXT NOT NULL,updated_at INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE block(id TEXT PRIMARY KEY NOT NULL,occurred_at INTEGER NOT NULL,
        kind TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,parent_id TEXT REFERENCES block(id) ON DELETE SET NULL,
        value TEXT NOT NULL,unit TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)""")
    execSQL("""CREATE TABLE block_reference(source TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        target TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,PRIMARY KEY(source,target),CHECK(source<>target))""")
    execSQL("CREATE INDEX block_backlinks ON block_reference(target,source)")
    execSQL("CREATE INDEX block_time ON block(occurred_at,id)")
    execSQL("CREATE INDEX block_parent ON block(parent_id,occurred_at)")
    execSQL("CREATE INDEX block_kind ON block(kind,occurred_at,id)")
    execSQL("""CREATE TABLE block_page(block_id TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        page_id TEXT NOT NULL REFERENCES page(id) ON DELETE CASCADE,origin TEXT NOT NULL,PRIMARY KEY(block_id,page_id))""")
    execSQL("CREATE INDEX page_blocks ON block_page(page_id,block_id)")
    execSQL("""CREATE TABLE block_source(block_id TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        memory_id TEXT NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE,PRIMARY KEY(block_id,memory_id))""")
    execSQL("CREATE INDEX source_blocks ON block_source(memory_id,block_id)")
    execSQL("""CREATE TABLE journal_pending(memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id)
        ON DELETE CASCADE,started_at INTEGER NOT NULL)""")
    execSQL("CREATE INDEX journal_pending_time ON journal_pending(started_at,memory_id)")
    execSQL("""CREATE TRIGGER journal_capture AFTER INSERT ON ambient_memory BEGIN
        INSERT INTO journal_pending VALUES(NEW.id,NEW.started_at);
    END""")
    execSQL("CREATE TABLE journal_summary(day_start INTEGER PRIMARY KEY,day_end INTEGER NOT NULL,content TEXT NOT NULL)")
    execSQL("CREATE TABLE journal_dirty(occurred_at INTEGER PRIMARY KEY)")
    createSummaryTriggers()
    execSQL("""CREATE TABLE journal_chat(id INTEGER PRIMARY KEY AUTOINCREMENT,user INTEGER NOT NULL,
        content TEXT NOT NULL,links TEXT NOT NULL,steps TEXT NOT NULL,created_at INTEGER NOT NULL)""")
}

private fun SQLiteDatabase.createSummaryTriggers() {
    execSQL("""CREATE TRIGGER block_summary_INSERT AFTER INSERT ON block
        WHEN NOT EXISTS (SELECT 1 FROM journal_summary WHERE day_start<=NEW.occurred_at AND day_end>NEW.occurred_at)
        BEGIN
            INSERT OR IGNORE INTO journal_dirty VALUES(NEW.occurred_at);
        END""")
    execSQL("""CREATE TRIGGER block_summary_UPDATE AFTER UPDATE OF title,body,kind,value,unit ON block BEGIN
        DELETE FROM journal_summary WHERE day_start<=OLD.occurred_at AND day_end>OLD.occurred_at;
    END""")
}

internal fun SQLiteDatabase.upgradeDailySummary(now: java.time.ZonedDateTime) {
    execSQL("DROP TRIGGER IF EXISTS block_summary_INSERT")
    execSQL("DROP TRIGGER IF EXISTS block_summary_UPDATE")
    createSummaryTriggers()
    val today = MemoryDay(now.toLocalDate(), now.zone)
    if (now < today.summaryTime) {
        execSQL("INSERT OR IGNORE INTO journal_dirty SELECT day_start FROM journal_summary WHERE day_start=?", arrayOf(today.start))
    }
}

internal enum class CalendarMarker { CONTENT, SUMMARY }

internal object JournalStore {
    val changes = MutableStateFlow(0L)
    private val reference = Regex("""\[\[([^\[\]\n]{1,80})]]""")

    fun markedDays(db: SQLiteDatabase, start: java.time.LocalDate, end: java.time.LocalDate, zone: ZoneId): Map<java.time.LocalDate, CalendarMarker> {
        val from = start.atStartOfDay(zone).toInstant().toEpochMilli().toString()
        val until = end.atStartOfDay(zone).toInstant().toEpochMilli().toString()
        return db.rawQuery("""SELECT occurred_at,0 FROM block WHERE occurred_at>=? AND occurred_at<?
            UNION ALL SELECT started_at,0 FROM ambient_memory WHERE started_at>=? AND started_at<?
            UNION ALL SELECT day_start,1 FROM journal_summary WHERE day_start>=? AND day_start<?
            AND NOT EXISTS (SELECT 1 FROM journal_dirty WHERE occurred_at=day_start)""",
            arrayOf(from,until,from,until,from,until)).use { rows ->
            buildMap {
                while (rows.moveToNext()) {
                    val date = Instant.ofEpochMilli(rows.getLong(0)).atZone(zone).toLocalDate()
                    if (rows.getInt(1) == 1) put(date, CalendarMarker.SUMMARY)
                    else putIfAbsent(date, CalendarMarker.CONTENT)
                }
            }
        }
    }

    fun pages(db: SQLiteDatabase, includeUnlinked: Boolean = false): List<JournalPage> = db.rawQuery("""
        SELECT p.id,p.name,p.description,count(b.id) FROM page p
        LEFT JOIN block_page l ON l.page_id=p.id AND l.origin!='excluded'
        LEFT JOIN block b ON b.id=l.block_id GROUP BY p.id
        ${if (includeUnlinked) "" else "HAVING count(b.id) > 0"}
        ORDER BY max(p.updated_at,coalesce(max(b.occurred_at),0)) DESC,p.name""",null).use {
        buildList { while (it.moveToNext()) add(JournalPage(it.getString(0),it.getString(1),it.getString(2),it.getInt(3))) }
    }

    fun blocks(db: SQLiteDatabase, start: Long = 0, end: Long = Long.MAX_VALUE, page: String? = null,
        query: String = "", id: String? = null, parent: String? = null,
        limit: Int = 101, offset: Int = 0, ascending: Boolean = false): List<JournalBlock> {
        val args = mutableListOf(start.toString(),end.toString())
        val filter = buildString {
            if (parent != null) { append(" AND b.parent_id=?"); args.add(parent) }
            if (page != null) {
                append(" AND b.id IN (SELECT block_id FROM block_page WHERE page_id=? AND origin!='excluded')")
                args.add(page)
            }
            if (id != null) { append(" AND b.id=?"); args.add(id) }
            if (query.isNotBlank()) {
                append(""" AND (instr(lower(b.title||' '||b.body||' '||b.value||' '||b.unit),lower(?))>0 OR b.id IN
                    (SELECT block_id FROM block_page l JOIN page p ON p.id=l.page_id
                    WHERE l.origin!='excluded' AND instr(lower(p.name),lower(?))>0))""")
                args.add(query); args.add(query)
            }
        }
        val order = if (ascending) "ASC" else "DESC"
        return db.rawQuery("""SELECT b.id,b.occurred_at,b.kind,b.title,b.body,b.parent_id,b.done,b.revision,b.value,b.unit,
            (SELECT group_concat(page_id) FROM block_page WHERE block_id=b.id AND origin!='excluded')
            FROM block b WHERE occurred_at>=? AND occurred_at<? $filter
            ORDER BY occurred_at $order,b.rowid $order LIMIT $limit OFFSET $offset""",args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(JournalBlock(c.getString(0),c.getLong(1),c.getString(2),
                    c.getString(3),c.getString(4),c.getString(5),c.getString(10)?.split(',')?.toSet().orEmpty(),
                    c.getInt(6)!=0,c.getInt(7),c.getString(8),c.getString(9)))
            }
        }
    }

    fun sourceIds(db: SQLiteDatabase, block: String): List<String> = db.rawQuery("""
        SELECT m.id FROM block_source s JOIN ambient_memory m ON s.memory_id=m.id
        WHERE s.block_id=? ORDER BY m.started_at,m.id""",arrayOf(block)).use {
        buildList { while (it.moveToNext()) add(it.getString(0)) }
    }

    fun sources(db: SQLiteDatabase, block: String): List<MemorySegment> =
        sourceIds(db,block).mapNotNull { MemoryStore.read(db,it) }

    fun pending(db: SQLiteDatabase, cutoff: Long, limit: Int): List<MemorySegment> = db.rawQuery("""
        SELECT p.memory_id FROM journal_pending p JOIN ambient_memory m ON m.id=p.memory_id
        WHERE p.started_at<=? AND m.ended_at<=? ORDER BY p.started_at,p.memory_id LIMIT ?""",
        arrayOf(cutoff.toString(),cutoff.toString(),limit.toString())).use {
        val zone = ZoneId.systemDefault()
        buildList<MemorySegment> {
            var size = 0
            while (it.moveToNext()) {
                val row = MemoryStore.read(db,it.getString(0)) ?: continue
                if (isNotEmpty() && (size + row.text.length > 12000 ||
                    Instant.ofEpochMilli(first().startedAt).atZone(zone).toLocalDate() !=
                    Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDate())) break
                add(row)
                size += row.text.length
            }
        }
    }

    private suspend fun <T> write(context: Context, action: SQLiteDatabase.() -> T) =
        SessionStore.locked(context) { db -> db.inTransaction(action) }.also { changes.update { it + 1 } }

    internal fun put(db: SQLiteDatabase, old: JournalBlock?, at: Long, draft: EntryDraft, parent: String?,
        automatic: Boolean = false): String = with(db) {
        require(draft.title.isNotBlank() && draft.kind in journalKinds && draft.validDetails())
        val id = old?.id ?: UUID.randomUUID().toString()
        if (old == null) execSQL("INSERT INTO block(id,occurred_at,kind,title,body,parent_id,value,unit) VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id,at,draft.kind,draft.title,draft.body,parent,draft.value,draft.unit))
        else {
            val values = android.content.ContentValues().apply {
                put("title",draft.title); put("body",draft.body); put("kind",draft.kind)
                put("value",draft.value); put("unit",draft.unit)
                put("revision",old.revision+1)
                if (draft.kind != "todo") put("done",0)
            }
            check(update("block",values,"id=? AND revision=?",arrayOf(id,old.revision.toString())) == 1)
            execSQL("DELETE FROM block_page WHERE block_id=? AND origin IN ('name','inline')",arrayOf(id))
        }
        val text = listOf(draft.title,draft.body,draft.value,draft.unit).joinToString(" ")
        if (!automatic) for (match in reference.findAll(text)) {
            val name = match.groupValues[1].trim()
            if (name.isBlank()) continue
            if (old == null) ensurePage(name)
            execSQL("""INSERT INTO block_page SELECT ?,id,'inline' FROM page WHERE name=?
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin='inline' WHERE origin='excluded'""",arrayOf(id,name))
        }
        for (page in draft.pages) execSQL("INSERT OR REPLACE INTO block_page VALUES(?,?,?)",
            arrayOf(id,page,"agent"))
        if (!automatic) execSQL("INSERT OR IGNORE INTO block_page SELECT ?,id,'name' FROM page WHERE instr(lower(?),lower(name))>0",arrayOf(id,text))
        for (source in draft.sources) execSQL("INSERT INTO block_source VALUES(?,?)",arrayOf(id,source))
        id
    }

    suspend fun saveBlock(context: Context, old: JournalBlock?, at: Long, draft: EntryDraft, parent: String?) =
        write(context) { put(this,old,at,draft,parent) }

    private fun SQLiteDatabase.deleteEntry(old: JournalBlock) {
        check(delete("block","id=? AND revision=?",arrayOf(old.id,old.revision.toString()))==1)
        execSQL("DELETE FROM journal_summary WHERE day_start<=? AND day_end>?",arrayOf(old.at,old.at))
        execSQL("INSERT OR IGNORE INTO journal_dirty VALUES(?)", arrayOf(old.at))
    }

    suspend fun deleteEntry(context: Context, old: JournalBlock) = write(context) {
        val current = blocks(this, id = old.id).single()
        check(current.revision == old.revision)
        execSQL("UPDATE block SET parent_id=?, revision=revision+1 WHERE parent_id=?",
            arrayOf<Any?>(current.parent, old.id))
        deleteEntry(old)
    }

    suspend fun editEntry(context: Context, old: JournalBlock, draft: EntryDraft) = write(context) {
        require(draft.kind == old.kind && draft.title.length <= 4000 && draft.body.length <= 4000)
        put(this, old, old.at, draft, old.parent)
        execSQL("INSERT OR IGNORE INTO journal_dirty VALUES(?)", arrayOf(old.at))
    }

    private fun SQLiteDatabase.requireCurrent(page: JournalPage) {
        check(pages(this).any { it == page })
    }

    suspend fun renamePage(context: Context, page: JournalPage, name: String) = write(context) {
        requireCurrent(page)
        require(name.isNotBlank() && name.length <= 80 && name.none { it == '[' || it == ']' || it.isISOControl() })
        execSQL("UPDATE page SET name=?,updated_at=? WHERE id=?", arrayOf(name,System.currentTimeMillis(),page.id))
        execSQL("UPDATE block_page SET origin='agent' WHERE page_id=? AND origin!='excluded'", arrayOf(page.id))
    }

    suspend fun removePage(context: Context, page: JournalPage, mergeInto: JournalPage? = null) = write(context) {
        requireCurrent(page)
        if (mergeInto != null) {
            require(mergeInto.id != page.id)
            requireCurrent(mergeInto)
            execSQL("""INSERT INTO block_page(block_id,page_id,origin)
                SELECT block_id,?,'agent' FROM block_page WHERE page_id=? AND origin!='excluded'
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin='agent'""", arrayOf(mergeInto.id,page.id))
            execSQL("UPDATE page SET updated_at=? WHERE id=?", arrayOf(System.currentTimeMillis(),mergeInto.id))
        }
        check(delete("page","id=?",arrayOf(page.id)) == 1)
    }

    suspend fun changeSource(context: Context, source: MemorySegment, corrected: String?) {
        write(context) {
            val args = arrayOf(source.id, source.text)
            if (corrected == null) {
                check(delete("ambient_memory", "id=? AND text=?", args) == 1)
            } else {
                require(corrected.isNotBlank())
                val values = android.content.ContentValues().apply { put("text", corrected) }
                check(update("ambient_memory", values, "id=? AND text=?", args) == 1)
                delete("memory_vector", "memory_id=?", arrayOf(source.id))
            }
        }
        MemoryStore.changes.update { it + 1 }
        MemoryVectors.changes.update { it + 1 }
    }

    suspend fun applyChanges(context: Context, changes: List<JournalChange>) = write(context) {
        require(com.locusable.admh.data.settings.JournalPermissions.destructive(context))
        require(changes.isNotEmpty() && changes.map { it.original.id }.distinct().size==changes.size)
        changes.forEach { (old, title) ->
            if (title==null) {
                deleteEntry(old)
            } else {
                require(title.length in 1..4000)
                put(this,old,old.at,EntryDraft(title,old.body,old.kind,value=old.value,unit=old.unit),old.parent)
            }
        }
        changes.filter { it.newTitle!=null }.map { it.original.id }
    }

    suspend fun complete(context: Context, block: JournalBlock) = write(context) {
        execSQL("UPDATE block SET done=1-done,revision=revision+1 WHERE id=? AND kind='todo'",arrayOf(block.id))
    }

    fun related(db: SQLiteDatabase, id: String, incoming: Boolean): Map<String,String> {
        val (from,to) = if (incoming) "target" to "source" else "source" to "target"
        return db.rawQuery("SELECT b.id,b.title FROM block_reference r JOIN block b ON b.id=r.$to WHERE r.$from=? ORDER BY b.occurred_at DESC",
            arrayOf(id)).use { rows -> buildMap { while (rows.moveToNext()) put(rows.getString(0),rows.getString(1)) } }
    }

    private fun SQLiteDatabase.ensurePage(name: String) {
        execSQL("INSERT OR IGNORE INTO page(id,name,description,updated_at) VALUES(?,?,?,?)",
            arrayOf<Any>(UUID.randomUUID().toString(), name, "", System.currentTimeMillis()))
    }

    suspend fun commit(context: Context, rows: List<MemorySegment>, drafts: List<EntryDraft>) = write(context) {
        val sources = rows.associateBy { it.id }
        for (row in rows) {
            check(MemoryStore.read(this, row.id)?.text == row.text)
            check(delete("journal_pending","memory_id=?",arrayOf(row.id)) == 1)
        }
        val ids = mutableListOf<String>()
        for (draft in drafts) {
            val evidence = draft.sources.map { sources.getValue(it) }
            val at = evidence.minOf { it.startedAt }
            val blockId = put(this, null, at, draft, if (draft.parentIndex < 0) null else ids[draft.parentIndex], true)
            ids.add(blockId)
            for (candidate in draft.newPages) {
                val name = candidate.trim()
                if (name.length !in 1..80 || name.any { it == '[' || it == ']' || it.isISOControl() }) continue
                if (evidence.none { it.text.contains(name, ignoreCase = true) }) continue
                ensurePage(name)
                execSQL("INSERT OR IGNORE INTO block_page SELECT ?,id,'agent' FROM page WHERE name=?", arrayOf(blockId, name))
            }
        }
    }

    fun messages(db: SQLiteDatabase, query: String = "", limit: Int = 50, id: Long? = null,
        start: Long = 0, end: Long = Long.MAX_VALUE, offset: Int = 0): List<JournalMessage> =
        db.rawQuery("""SELECT id,user,content,links,steps,created_at FROM journal_chat
            WHERE ${if(id==null) "instr(lower(content),lower(?))>0" else "id=?"} AND created_at>=? AND created_at<? ORDER BY id DESC LIMIT ? OFFSET ?""",
            arrayOf(id?.toString() ?: query,start.toString(),end.toString(),limit.toString(),offset.toString())).use {
            buildList { while (it.moveToNext()) add(JournalMessage(it.getLong(0),it.getInt(1)!=0,it.getString(2),
                it.getString(3).split(',').filter(String::isNotEmpty),it.getString(4).lines().filter(String::isNotBlank),it.getLong(5))) }
        }

    suspend fun message(context: Context, user: Boolean, text: String, links: List<String> = emptyList(),
        steps: List<String> = emptyList()) = write(context) {
        execSQL("INSERT INTO journal_chat(user,content,links,steps,created_at) VALUES(?,?,?,?,?)",
            arrayOf<Any>(if (user) 1 else 0,text,links.joinToString(","),steps.joinToString("\n") { it.replace('\n',' ') },System.currentTimeMillis()))
    }

    suspend fun summary(context: Context, day: MemoryDay, snapshot: List<JournalBlock>, text: String) = write(context) {
        val current = blocks(this,day.start,day.end,limit=Int.MAX_VALUE,ascending=true)
        val revisions = current.associate { it.id to it.revision }
        if (snapshot.any { revisions[it.id] != it.revision }) return@write false
        execSQL("INSERT OR REPLACE INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(day.start,day.end,text))
        execSQL("DELETE FROM journal_dirty WHERE occurred_at>=? AND occurred_at<?",arrayOf(day.start,day.end))
        true
    }

    suspend fun clear(context: Context) = write(context) { delete("journal_chat",null,null); true }
}
