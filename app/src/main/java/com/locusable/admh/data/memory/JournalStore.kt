package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryDay
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class JournalPage(val id: String, val name: String, val description: String, val count: Int = 0,
    val aliases: List<String> = emptyList())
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
    val existingRoot: JournalBlock? = null, val mergeInto: JournalBlock? = null,
    val people: Set<String> = emptySet(),
) {
    fun forCommit(): EntryDraft {
        val old = mergeInto ?: return this
        require(old.kind == "note" && kind == "note" && body.isNotBlank() &&
            existingRoot == null && parentIndex == -1) { "合并 note 时 parent 填 -1，body 写新增信息" }
        val combined = if (old.body.isBlank()) body else old.body + "\n" + body
        require(combined.length <= 4000) { "合并超过4000字，请改为子记录" }
        return copy(title = old.title, body = combined)
    }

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

private fun pageNamePattern(names: Collection<String>): Regex? {
    val values = names.map { it.trim() }.filter { it.isNotEmpty() }
        .distinctBy { it.lowercase(Locale.ROOT) }.sortedByDescending { it.length }
    if (values.isEmpty()) return null
    return Regex(values.joinToString("|") { Regex.escape(it) }, RegexOption.IGNORE_CASE)
}

internal fun SQLiteDatabase.canonicalPageText(text: String): String {
    if (text.isEmpty()) return text
    val replacements = mutableMapOf<String, String>()
    rawQuery("SELECT a.name,p.name FROM page_alias a JOIN page p ON p.id=a.page_id", null).use { cursor ->
        while (cursor.moveToNext()) {
            replacements[cursor.getString(0).lowercase(Locale.ROOT)] = cursor.getString(1)
        }
    }
    if (replacements.isEmpty()) return text
    val pattern = pageNamePattern(replacements.keys) ?: return text
    return pattern.replace(text) { replacements[it.value.lowercase(Locale.ROOT)] ?: it.value }
}

internal fun SQLiteDatabase.createJournal() {
    execSQL("""CREATE TABLE page(id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL COLLATE NOCASE UNIQUE,
        description TEXT NOT NULL,updated_at INTEGER NOT NULL)""")
    createPageAliases()
    execSQL("""CREATE TABLE block(id TEXT PRIMARY KEY NOT NULL,occurred_at INTEGER NOT NULL,
        kind TEXT NOT NULL,title TEXT NOT NULL,body TEXT NOT NULL,parent_id TEXT REFERENCES block(id) ON DELETE SET NULL,
        value TEXT NOT NULL,unit TEXT NOT NULL,done INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)""")
    execSQL("""CREATE TABLE block_reference(source TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        target TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,PRIMARY KEY(source,target),CHECK(source<>target))""")
    execSQL("CREATE INDEX block_backlinks ON block_reference(target,source)")
    execSQL("CREATE INDEX block_time ON block(occurred_at,id)")
    execSQL("CREATE INDEX block_parent ON block(parent_id,occurred_at)")
    execSQL("CREATE INDEX block_kind ON block(kind,occurred_at,id)")
    createEventReview()
    execSQL("""CREATE TABLE block_page(block_id TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        page_id TEXT NOT NULL REFERENCES page(id) ON DELETE CASCADE,origin TEXT NOT NULL,PRIMARY KEY(block_id,page_id))""")
    execSQL("CREATE INDEX page_blocks ON block_page(page_id,block_id)")
    execSQL("""CREATE TABLE block_source(block_id TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        memory_id TEXT NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE,PRIMARY KEY(block_id,memory_id))""")
    execSQL("CREATE INDEX source_blocks ON block_source(memory_id,block_id)")
    execSQL("""CREATE TABLE journal_pending(memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id)
        ON DELETE CASCADE,started_at INTEGER NOT NULL)""")
    execSQL("CREATE INDEX journal_pending_time ON journal_pending(started_at,memory_id)")
    execSQL("""CREATE TRIGGER journal_capture AFTER INSERT ON ambient_memory WHEN NEW.low_info=0 BEGIN
        INSERT INTO journal_pending VALUES(NEW.id,NEW.started_at);
    END""")
    execSQL("CREATE TABLE journal_summary(day_start INTEGER PRIMARY KEY,day_end INTEGER NOT NULL,content TEXT NOT NULL)")
    execSQL("CREATE TABLE journal_dirty(occurred_at INTEGER PRIMARY KEY)")
    createSummaryTriggers()
    createTaskCheckpoints()
    execSQL("""CREATE TABLE journal_chat(id INTEGER PRIMARY KEY AUTOINCREMENT,user INTEGER NOT NULL,
        content TEXT NOT NULL,links TEXT NOT NULL,steps TEXT NOT NULL,created_at INTEGER NOT NULL)""")
}

internal fun SQLiteDatabase.createPageAliases() {
    execSQL("""CREATE TABLE IF NOT EXISTS page_alias(page_id TEXT NOT NULL REFERENCES page(id) ON DELETE CASCADE,
        name TEXT NOT NULL COLLATE NOCASE UNIQUE,created_at INTEGER NOT NULL,PRIMARY KEY(page_id,name))""")
    execSQL("CREATE INDEX IF NOT EXISTS page_alias_page ON page_alias(page_id)")
}

internal fun SQLiteDatabase.migrateLowInformationTranscripts() {
    val hasLowInfo = rawQuery("PRAGMA table_info(ambient_memory)", null).use { columns ->
        val name = columns.getColumnIndexOrThrow("name")
        generateSequence { if (columns.moveToNext()) columns.getString(name) else null }.any { it == "low_info" }
    }
    if (!hasLowInfo) execSQL("ALTER TABLE ambient_memory ADD COLUMN low_info INTEGER NOT NULL DEFAULT 0")
    val rows = buildList {
        rawQuery("SELECT id,text FROM ambient_memory", null).use { cursor ->
            while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
        }
    }
    for ((id, text) in rows) {
        execSQL("UPDATE ambient_memory SET low_info=? WHERE id=?", arrayOf<Any>(
            if (com.locusable.admh.domain.text.isLowInformationTranscript(text)) 1 else 0, id))
    }
    execSQL("DROP TRIGGER IF EXISTS journal_capture")
    execSQL("""CREATE TRIGGER journal_capture AFTER INSERT ON ambient_memory WHEN NEW.low_info=0 BEGIN
        INSERT INTO journal_pending VALUES(NEW.id,NEW.started_at);
    END""")
    restoreLinkedLowInformation()
    execSQL("DELETE FROM journal_pending WHERE memory_id IN (SELECT id FROM ambient_memory WHERE low_info=1)")
}

internal fun SQLiteDatabase.restoreLinkedLowInformation() {
    execSQL("UPDATE ambient_memory SET low_info=0 WHERE id IN (SELECT memory_id FROM block_source)")
}

private fun SQLiteDatabase.createSummaryTriggers() {
    execSQL("""CREATE TRIGGER block_summary_INSERT AFTER INSERT ON block
        WHEN NOT EXISTS (SELECT 1 FROM journal_summary WHERE day_start<=NEW.occurred_at AND day_end>NEW.occurred_at)
        BEGIN
            INSERT OR IGNORE INTO journal_dirty VALUES(NEW.occurred_at);
        END""")
}

internal fun SQLiteDatabase.createTaskCheckpoints() {
    execSQL("CREATE INDEX IF NOT EXISTS event_review_due ON event_review(last_at,first_at,root_id)")
    execSQL("DROP TRIGGER IF EXISTS block_summary_UPDATE")
    execSQL("""CREATE TABLE IF NOT EXISTS journal_checkpoint(
        fingerprint TEXT PRIMARY KEY NOT NULL, created_at INTEGER NOT NULL, result TEXT NOT NULL)""")
    execSQL("CREATE INDEX IF NOT EXISTS checkpoint_time ON journal_checkpoint(created_at)")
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
            UNION ALL SELECT started_at,0 FROM ambient_memory WHERE started_at>=? AND started_at<? AND low_info=0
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

    fun pages(db: SQLiteDatabase, includeUnlinked: Boolean = false): List<JournalPage> {
        val aliases = mutableMapOf<String, MutableList<String>>()
        db.rawQuery("SELECT page_id,name FROM page_alias ORDER BY created_at,name", null).use { cursor ->
            while (cursor.moveToNext()) {
                aliases.getOrPut(cursor.getString(0)) { mutableListOf() }.add(cursor.getString(1))
            }
        }
        return db.rawQuery("""
            SELECT p.id,p.name,p.description,count(b.id) FROM page p
            LEFT JOIN block_page l ON l.page_id=p.id AND l.origin!='excluded'
            LEFT JOIN block b ON b.id=l.block_id GROUP BY p.id
            ${if (includeUnlinked) "" else "HAVING count(b.id) > 0"}
            ORDER BY max(p.updated_at,coalesce(max(b.occurred_at),0)) DESC,p.name""",null).use {
            buildList {
                while (it.moveToNext()) add(JournalPage(it.getString(0),it.getString(1),it.getString(2),it.getInt(3),
                    aliases[it.getString(0)].orEmpty()))
            }
        }
    }

    fun blocks(db: SQLiteDatabase, start: Long = 0, end: Long = Long.MAX_VALUE, page: String? = null,
        query: String = "", id: String? = null, parent: String? = null,
        limit: Int = 101, offset: Int = 0, ascending: Boolean = false, recordedOnly: Boolean = false,
        descendantOf: String? = null, kind: String? = null, rootsOnly: Boolean = false,
        selfOnly: Boolean = false): List<JournalBlock> {
        val args = mutableListOf(start.toString(),end.toString())
        val filter = buildString {
            if (kind != null) { require(kind in journalKinds); append(" AND b.kind=?"); args.add(kind) }
            if (rootsOnly) append(" AND b.parent_id IS NULL")
            if (selfOnly) append(" AND " + selfSourceFilter)
            if (recordedOnly) append(" AND EXISTS (SELECT 1 FROM block_source s WHERE s.block_id=b.id)")
            if (parent != null) { append(" AND b.parent_id=?"); args.add(parent) }
            if (descendantOf != null) {
                append(""" AND b.id IN (WITH RECURSIVE topics(id) AS (
                    SELECT id FROM block WHERE parent_id=?
                    UNION SELECT child.id FROM block child JOIN topics ON child.parent_id=topics.id
                ) SELECT id FROM topics WHERE id<>?)""")
                args.add(descendantOf)
                args.add(descendantOf)
            }
            if (page != null) {
                append(" AND b.id IN (SELECT block_id FROM block_page WHERE page_id=? AND origin!='excluded')")
                args.add(page)
            }
            if (id != null) { append(" AND b.id=?"); args.add(id) }
            if (query.isNotBlank()) {
                append(""" AND (instr(lower(b.title||' '||b.body||' '||b.value||' '||b.unit),lower(?))>0 OR b.id IN
                    (SELECT block_id FROM block_page l JOIN page p ON p.id=l.page_id
                    WHERE l.origin!='excluded' AND instr(lower(p.name),lower(?))>0) OR b.id IN
                    (SELECT block_id FROM block_page l JOIN page_alias a ON a.page_id=l.page_id
                    WHERE l.origin!='excluded' AND instr(lower(a.name),lower(?))>0))""")
                args.add(query); args.add(query); args.add(query)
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
        WHERE p.started_at<=? AND m.ended_at<=? AND m.low_info=0 ORDER BY p.started_at,p.memory_id LIMIT ?""",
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

    internal suspend fun <T> write(context: Context, index: Boolean = true, action: SQLiteDatabase.() -> T) =
        SessionStore.locked(context) { db -> db.inTransaction(action) }.also {
            changes.update { it + 1 }
            if (index) JournalVectors.changes.update { it + 1 }
        }

    internal fun put(db: SQLiteDatabase, old: JournalBlock?, at: Long, draft: EntryDraft, parent: String?,
        automatic: Boolean = false, newId: String? = null): String = with(db) {
        require(draft.title.isNotBlank() && draft.kind in journalKinds && draft.validDetails())
        val title = canonicalPageText(draft.title)
        val body = canonicalPageText(draft.body)
        val value = canonicalPageText(draft.value)
        val unit = canonicalPageText(draft.unit)
        val id = old?.id ?: newId ?: UUID.randomUUID().toString()
        if (old == null) execSQL("INSERT INTO block(id,occurred_at,kind,title,body,parent_id,value,unit) VALUES(?,?,?,?,?,?,?,?)",
            arrayOf<Any?>(id,at,draft.kind,title,body,parent,value,unit))
        else {
            val values = android.content.ContentValues().apply {
                put("title",title); put("body",body); put("kind",draft.kind)
                put("value",value); put("unit",unit)
                put("revision",old.revision+1)
                if (draft.kind != "todo") put("done",0)
            }
            check(update("block",values,"id=? AND revision=?",arrayOf(id,old.revision.toString())) == 1)
            if (!automatic) invalidateSummary(old.at)
            if (!automatic) execSQL("DELETE FROM block_page WHERE block_id=? AND origin IN ('name','inline')",arrayOf(id))
        }
        val text = listOf(title,body,value,unit).joinToString(" ")
        if (!automatic) for (match in reference.findAll(text)) {
            val name = match.groupValues[1].trim()
            if (name.isBlank()) continue
            val pageId = ensurePage(name)
            execSQL("INSERT OR IGNORE INTO block_page(block_id,page_id,origin) VALUES(?,?,'inline')",arrayOf(id,pageId))
        }
        for (page in draft.pages) execSQL("""INSERT INTO block_page VALUES(?,?,'agent')
            ON CONFLICT(block_id,page_id) DO UPDATE SET origin='agent' WHERE block_page.origin IN ('name','inline')""",
            arrayOf(id,page))
        if (!automatic) execSQL("INSERT OR IGNORE INTO block_page SELECT ?,id,'name' FROM page WHERE instr(lower(?),lower(name))>0",arrayOf(id,text))
        for (source in draft.sources) execSQL("INSERT OR IGNORE INTO block_source VALUES(?,?)",arrayOf(id,source))
        execSQL("UPDATE ambient_memory SET low_info=0 WHERE id IN (SELECT memory_id FROM block_source WHERE block_id=?)",arrayOf(id))
        id
    }

    suspend fun saveBlock(context: Context, old: JournalBlock?, at: Long, draft: EntryDraft, parent: String?,
        historyLabel: String? = null) = write(context) {
        if (historyLabel == null) return@write put(this,old,at,draft,parent)
        val id = old?.id ?: UUID.randomUUID().toString()
        JournalHistory.record(context,this,ChangeScope(setOf(id)),historyLabel,old == null) {
            put(this,old,at,draft,parent,newId=id)
        }
    }

    private fun SQLiteDatabase.deleteEntry(old: JournalBlock) {
        check(delete("block","id=? AND revision=?",arrayOf(old.id,old.revision.toString()))==1)
        invalidateSummary(old.at)
    }

    internal fun SQLiteDatabase.invalidateSummary(at: Long) {
        execSQL("DELETE FROM journal_summary WHERE day_start<=? AND day_end>?",arrayOf(at,at))
        execSQL("INSERT OR IGNORE INTO journal_dirty VALUES(?)", arrayOf(at))
    }

    suspend fun applyChanges(context: Context, changes: List<JournalChange>, label: String = changes.joinToString { it.original.title }) = write(context) {
        require(com.locusable.admh.data.settings.JournalPermissions.destructive(context))
        require(changes.isNotEmpty() && changes.map { it.original.id }.distinct().size==changes.size)
        val affected = changes.mapTo(mutableSetOf()) { it.original.id }
        for ((old,title) in changes) if (title == null) {
            blocks(this,parent=old.id,limit=Int.MAX_VALUE).mapTo(affected) { it.id }
        }
        JournalHistory.record(context,this,ChangeScope(affected),label,true) {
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
    }

    suspend fun complete(context: Context, block: JournalBlock) = write(context) {
        execSQL("UPDATE block SET done=1-done,revision=revision+1 WHERE id=? AND kind='todo'",arrayOf(block.id))
    }

    fun related(db: SQLiteDatabase, id: String, incoming: Boolean): Map<String,String> {
        val (from,to) = if (incoming) "target" to "source" else "source" to "target"
        return db.rawQuery("SELECT b.id,b.title FROM block_reference r JOIN block b ON b.id=r.$to WHERE r.$from=? ORDER BY b.occurred_at DESC",
            arrayOf(id)).use { rows -> buildMap { while (rows.moveToNext()) put(rows.getString(0),rows.getString(1)) } }
    }

    private fun SQLiteDatabase.pageIdByName(name: String): String? {
        rawQuery("SELECT id FROM page WHERE name=? COLLATE NOCASE LIMIT 1", arrayOf(name)).use {
            if (it.moveToFirst()) return it.getString(0)
        }
        rawQuery("SELECT page_id FROM page_alias WHERE name=? COLLATE NOCASE LIMIT 1", arrayOf(name)).use {
            if (it.moveToFirst()) return it.getString(0)
        }
        return null
    }

    private fun SQLiteDatabase.ensurePage(name: String): String {
        pageIdByName(name)?.let { return it }
        val id = UUID.randomUUID().toString()
        execSQL("INSERT INTO page(id,name,description,updated_at) VALUES(?,?,?,?)",
            arrayOf<Any>(id, name, "", System.currentTimeMillis()))
        return id
    }

    internal fun SQLiteDatabase.linkMentions(block: String, names: Collection<String>, evidence: List<String>) {
        for (name in groundedEntities(names,evidence)) {
            val pageId = ensurePage(name)
            execSQL("INSERT OR IGNORE INTO block_page(block_id,page_id,origin) VALUES(?,?,'agent')",arrayOf(block,pageId))
        }
    }

    private fun SQLiteDatabase.insertAlias(pageId: String, name: String, now: Long) {
        execSQL("INSERT OR REPLACE INTO page_alias(page_id,name,created_at) VALUES(?,?,?)",
            arrayOf<Any>(pageId, name, now))
    }

    private fun SQLiteDatabase.promotePageName(page: JournalPage, newName: String, now: Long) {
        delete("page_alias", "name=? COLLATE NOCASE", arrayOf(newName))
        if (!page.name.equals(newName, true)) insertAlias(page.id, page.name, now)
        execSQL("UPDATE page SET name=?,updated_at=? WHERE id=?", arrayOf<Any>(newName, now, page.id))
    }

    private fun SQLiteDatabase.rewritePageNames(oldNames: Collection<String>, newName: String): Boolean {
        val names = (oldNames + newName)
        val pattern = pageNamePattern(names) ?: return false
        fun renamed(value: String) = pattern.replace(value) { newName }

        val summaries = buildList {
            rawQuery("SELECT day_start,day_end,content FROM journal_summary", null).use { cursor ->
                while (cursor.moveToNext()) add(Triple(cursor.getLong(0), cursor.getLong(1), cursor.getString(2)))
            }
        }
        val blocks = buildList {
            rawQuery("SELECT id,title,body,value,unit FROM block", null).use { cursor ->
                while (cursor.moveToNext()) add(
                    listOf(cursor.getString(0), cursor.getString(1), cursor.getString(2),
                        cursor.getString(3), cursor.getString(4))
                )
            }
        }
        for (row in blocks) {
            val nextTitle = renamed(row[1])
            val nextBody = renamed(row[2])
            val nextValue = renamed(row[3])
            val nextUnit = renamed(row[4])
            if (nextTitle != row[1] || nextBody != row[2] || nextValue != row[3] || nextUnit != row[4]) {
                execSQL("UPDATE block SET title=?,body=?,value=?,unit=?,revision=revision+1 WHERE id=?",
                    arrayOf<Any>(nextTitle, nextBody, nextValue, nextUnit, row[0]))
            }
        }
        // The block trigger deletes summaries on title/body updates. The rename is only a name substitution,
        // so restore the summaries with the same substitution instead of forcing the day to be regenerated.
        for ((start, end, content) in summaries) {
            execSQL("INSERT OR REPLACE INTO journal_summary(day_start,day_end,content) VALUES(?,?,?)",
                arrayOf<Any>(start, end, renamed(content)))
        }

        val pageRows = buildList {
            rawQuery("SELECT id,description FROM page", null).use { cursor ->
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
            }
        }
        for ((id, description) in pageRows) {
            val next = renamed(description)
            if (next != description) execSQL("UPDATE page SET description=? WHERE id=?", arrayOf<Any>(next, id))
        }

        val chats = buildList {
            rawQuery("SELECT id,content,steps FROM journal_chat", null).use { cursor ->
                while (cursor.moveToNext()) add(Triple(cursor.getLong(0), cursor.getString(1), cursor.getString(2)))
            }
        }
        for ((id, content, steps) in chats) {
            val nextContent = renamed(content)
            val nextSteps = renamed(steps)
            if (nextContent != content || nextSteps != steps) {
                execSQL("UPDATE journal_chat SET content=?,steps=? WHERE id=?",
                    arrayOf<Any>(nextContent, nextSteps, id))
            }
        }

        var memoryChanged = false
        val memories = buildList {
            rawQuery("SELECT id,text FROM ambient_memory", null).use { cursor ->
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
            }
        }
        for ((id, text) in memories) {
            val next = renamed(text)
            if (next != text) {
                val lowInfo = if (com.locusable.admh.domain.text.isLowInformationTranscript(next)) 1 else 0
                execSQL("UPDATE ambient_memory SET text=?,low_info=? WHERE id=?", arrayOf<Any>(next, lowInfo, id))
                execSQL("UPDATE ambient_memory SET low_info=0 WHERE id IN (SELECT memory_id FROM block_source WHERE memory_id=?)", arrayOf(id))
                if (lowInfo == 1) execSQL("DELETE FROM journal_pending WHERE memory_id=?", arrayOf(id))
                delete("memory_vector", "memory_id=?", arrayOf(id))
                memoryChanged = true
            }
        }

        val memory = rawQuery("SELECT text FROM conversation_memory WHERE id=1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        if (memory != null) {
            val next = renamed(memory)
            if (next != memory) execSQL("UPDATE conversation_memory SET text=? WHERE id=1", arrayOf<Any>(next))
        }
        return memoryChanged
    }

    suspend fun renamePage(context: Context, pageId: String, requestedName: String): String {
        val newName = requestedName.trim()
        require(newName.length in 1..80 && newName.none { it == '[' || it == ']' || it.isISOControl() }) {
            "页面名称需为 1–80 个字符，不能包含方括号或控制字符"
        }
        val (resultId, memoryChanged) = write(context) {
            val all = pages(this, includeUnlinked = true)
            val source = all.firstOrNull { it.id == pageId } ?: throw IllegalArgumentException("页面不存在")
            if (source.name == newName) return@write pageId to false
            val target = all.firstOrNull { it.id != source.id && it.name.equals(newName, true) }
                ?: all.firstOrNull { it.id != source.id && it.aliases.any { alias -> alias.equals(newName, true) } }
            val now = System.currentTimeMillis()
            val oldNames = mutableListOf<String>()
            oldNames += source.name
            oldNames += source.aliases
            if (target == null) {
                promotePageName(source, newName, now)
                pageId to rewritePageNames(oldNames, newName)
            } else {
                if (target.name != newName) {
                    oldNames += target.name
                    oldNames += target.aliases
                    promotePageName(target, newName, now)
                }
                oldNames.filterNot { it.equals(newName, true) }.forEach { insertAlias(target.id, it, now) }
                val memoryChanged = rewritePageNames(oldNames, newName)
                execSQL("""INSERT INTO block_page(block_id,page_id,origin)
                    SELECT block_id,?, 'agent' FROM block_page WHERE page_id=? AND origin!='excluded'
                    ON CONFLICT(block_id,page_id) DO UPDATE SET origin='agent'""", arrayOf(target.id, source.id))
                val description = rawQuery("SELECT description FROM page WHERE id=?", arrayOf(target.id)).use {
                    if (it.moveToFirst()) it.getString(0) else ""
                }
                val sourceDescription = rawQuery("SELECT description FROM page WHERE id=?", arrayOf(source.id)).use {
                    if (it.moveToFirst()) it.getString(0) else ""
                }
                val mergedDescription = listOf(description, sourceDescription).map { it.trim() }
                    .filter { it.isNotEmpty() }.distinct().joinToString("\n")
                execSQL("UPDATE page SET description=?,updated_at=? WHERE id=?",
                    arrayOf<Any>(mergedDescription, now, target.id))
                delete("page", "id=?", arrayOf(source.id))
                target.id to memoryChanged
            }
        }
        if (memoryChanged) MemoryStore.changes.update { it + 1 }
        return resultId
    }

    suspend fun commit(context: Context, rows: List<MemorySegment>, drafts: List<EntryDraft>,
        pageDescriptions: Map<String, String> = emptyMap()) = write(context) {
        val sources = rows.associateBy { it.id }
        for (row in rows) {
            val current = checkNotNull(MemoryStore.read(this, row.id))
            check(current.text == row.text && current.speaker.status == row.speaker.status &&
                current.speaker.id == row.speaker.id && current.speakerIsSelf == row.speakerIsSelf)
            check(delete("journal_pending","memory_id=?",arrayOf(row.id)) == 1)
        }
        for (root in drafts.mapNotNull { it.existingRoot }.distinctBy { it.id }) {
            check(blocks(this, id = root.id).singleOrNull() == root)
        }
        val ids = mutableListOf<String>()
        for (draft in drafts) {
            val evidence = draft.sources.map { sources.getValue(it) }
            val at = evidence.minOf { it.startedAt }
            val parent = if (draft.parentIndex < 0) draft.existingRoot?.id else ids[draft.parentIndex]
            val blockId = put(this, draft.mergeInto, at, draft.forCommit(), parent, true)
            ids.add(blockId)
            queueReview(blockId, evidence, rows)
            linkMentions(blockId,draft.newPages + draft.people,evidence.map { it.text })
        }
        for ((name, description) in pageDescriptions) {
            val text = canonicalPageText(description.trim())
            if (text.isNotEmpty()) {
                pageIdByName(name)?.let { pageId ->
                    execSQL("UPDATE page SET description=? WHERE id=?", arrayOf(text, pageId))
                }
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
        steps: List<String> = emptyList()) = write(context, index = false) {
        execSQL("INSERT INTO journal_chat(user,content,links,steps,created_at) VALUES(?,?,?,?,?)",
            arrayOf<Any>(if (user) 1 else 0,canonicalPageText(text),links.joinToString(","),
                steps.joinToString("\n") { canonicalPageText(it).replace('\n',' ') },System.currentTimeMillis()))
    }

    suspend fun summary(context: Context, day: MemoryDay, snapshot: List<JournalBlock>, text: String) = write(context) {
        val boundary = day.summaryTime.toInstant().toEpochMilli()
        if (rawQuery("SELECT 1 FROM journal_pending WHERE started_at>=? AND started_at<? LIMIT 1",
                arrayOf(day.start.toString(),boundary.toString())).use { it.moveToFirst() }) return@write false
        val current = blocks(this,day.start,boundary,limit=Int.MAX_VALUE,ascending=true)
        val revisions = current.associate { it.id to it.revision }
        if (current.size != snapshot.size || snapshot.any { revisions[it.id] != it.revision }) return@write false
        execSQL("INSERT OR REPLACE INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(day.start,day.end,canonicalPageText(text)))
        execSQL("DELETE FROM journal_dirty WHERE occurred_at>=? AND occurred_at<?",arrayOf(day.start,day.end))
        true
    }

    suspend fun clear(context: Context) = write(context, index = false) { delete("journal_chat",null,null); true }
}
