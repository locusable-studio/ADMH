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

internal data class JournalPage(val id: String, val name: String, val description: String, val count: Int = 0,
    val aliases: List<String> = emptyList())
internal data class LinkedEntry(val id: String, val title: String, val at: Long)
internal data class JournalLinkCounts(val earlier: Int, val simultaneous: Int, val later: Int)
internal data class TranscriptLinks(val entries: List<Pair<String, String>>, val excludedPages: Set<String>)
internal interface JournalNode {
    val id: String
    val parent: String?
}

internal data class JournalHeading(
    override val id: String, val at: Long, val title: String, override val parent: String?,
) : JournalNode

internal data class JournalBlock(
    override val id: String, val at: Long, val kind: String, val title: String, val body: String,
    override val parent: String?, val pages: Set<String>, val done: Boolean, val revision: Int,
) : JournalNode

internal data class EntryDraft(
    val title: String, val body: String = "", val kind: String = "note",
    val pages: Set<String> = emptySet(), val sources: Set<String> = emptySet(), val parentIndex: Int = -1,
    val newPages: Set<String> = emptySet(),
    val existingRoot: JournalBlock? = null, val mergeInto: JournalBlock? = null,
    val people: Set<String> = emptySet(),
    val entities: List<EntityDecision> = emptyList(),
    val categories: Set<String> = emptySet(),
    val priorTopics: List<JournalBlock> = emptyList(),
) {
    fun forCommit(): EntryDraft {
        val old = mergeInto ?: return this
        require(old.kind == "note" && kind == "note" && body.isNotBlank() &&
            existingRoot == null && parentIndex == -1) { "merge_into 只能补充已有 note，body 写新增信息" }
        val combined = when {
            old.body.isBlank() -> body
            body in old.body.lines() || old.body == body -> old.body
            else -> old.body + "\n" + body
        }
        require(combined.length <= 4000) { "合并超过4000字，请精简新增内容或单独记录" }
        return copy(title = old.title, body = combined)
    }
}

internal val List<JournalChange>.isDangerous: Boolean
    get() = size > 1 || any { it.newTitle == null }
internal data class JournalMessage(val id: Long, val user: Boolean, val text: String, val links: List<String>,
    val steps: List<String>, val at: Long)
internal val journalKinds = listOf("note","todo")

internal const val blockColumns = "id,occurred_at,kind,title,body,parent_id,done,revision"

internal fun SQLiteDatabase.createBlockTable() {
    execSQL("""CREATE TABLE block(id TEXT PRIMARY KEY NOT NULL,occurred_at INTEGER NOT NULL,
        kind TEXT NOT NULL CHECK(kind IN ('note','todo')),title TEXT NOT NULL,body TEXT NOT NULL,
        parent_id TEXT REFERENCES block(id) ON DELETE SET NULL,
        done INTEGER NOT NULL DEFAULT 0,revision INTEGER NOT NULL DEFAULT 0)""")
    execSQL("CREATE INDEX block_time ON block(occurred_at,id)")
    execSQL("CREATE INDEX block_parent ON block(parent_id,occurred_at)")
    execSQL("CREATE INDEX block_kind ON block(kind,occurred_at,id)")
}

internal fun SQLiteDatabase.createJournal() {
    createBlockTable()
    createJournalRelations()
}

internal fun SQLiteDatabase.createJournalRelations() {
    execSQL("""CREATE TABLE page(id TEXT PRIMARY KEY NOT NULL,name TEXT NOT NULL COLLATE NOCASE UNIQUE,
        description TEXT NOT NULL,updated_at INTEGER NOT NULL)""")
    createPageAliases()
    execSQL("""CREATE TABLE block_reference(source TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        target TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,PRIMARY KEY(source,target),CHECK(source<>target))""")
    execSQL("CREATE INDEX block_backlinks ON block_reference(target,source)")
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

internal fun SQLiteDatabase.createJournalRecovery(legacySummaries: Boolean = false) {
    // Versions 11 and 12 no longer have the removed entries or their dates. Keep the local
    // snapshots, but don't supply them to chat as current evidence or silently bill for a full rebuild.
    execSQL("""CREATE TABLE journal_snapshot(day_start INTEGER PRIMARY KEY
        REFERENCES journal_summary(day_start) ON DELETE CASCADE)""")
    if (legacySummaries) execSQL("INSERT INTO journal_snapshot SELECT day_start FROM journal_summary")
    execSQL("""CREATE TABLE journal_retry(
        memory_id TEXT PRIMARY KEY NOT NULL REFERENCES journal_pending(memory_id) ON DELETE CASCADE,
        retry_at INTEGER NOT NULL, reason TEXT NOT NULL)""")
}

internal fun SQLiteDatabase.invalidateCurrentSummary(at: Long) {
    // Use the saved day's interval, including when the device has since changed zones.
    val start = rawQuery("""SELECT day_start FROM journal_summary WHERE day_start<=? AND day_end>?
        AND day_start NOT IN (SELECT day_start FROM journal_snapshot)""",
        arrayOf(at.toString(),(at + 30 * 60_000L).toString())).use {
        if (!it.moveToFirst()) return
        it.getLong(0)
    }
    delete("journal_summary","day_start=?",arrayOf(start.toString()))
    execSQL("INSERT OR IGNORE INTO journal_dirty VALUES(?)",arrayOf(at))
    JournalWork.success(this,"day/$start")
}

internal fun SQLiteDatabase.createSummaryTriggers() {
    execSQL("""CREATE TRIGGER block_summary_INSERT AFTER INSERT ON block
        WHEN NOT EXISTS (SELECT 1 FROM journal_summary WHERE day_start<=NEW.occurred_at AND day_end>NEW.occurred_at)
        BEGIN
            INSERT OR IGNORE INTO journal_dirty VALUES(NEW.occurred_at);
        END""")
}

internal fun SQLiteDatabase.createTaskCheckpoints() {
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

    // Search results are paginated and may omit another entry with the same title.
    fun hasUniqueTitle(db: SQLiteDatabase, row: JournalBlock): Boolean =
        // SQLite NOCASE is ASCII-only. Compare like the request matcher, including accented titles.
        db.rawQuery("SELECT id,title FROM block WHERE length(title)=length(?)", arrayOf(row.title)).use { rows ->
            var found = false
            while (rows.moveToNext()) {
                if (!rows.getString(1).equals(row.title, ignoreCase = true)) continue
                if (rows.getString(0) != row.id) return@use false
                found = true
            }
            found
        }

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

    private fun aliases(db: SQLiteDatabase): Map<String,List<String>> {
        val aliases = mutableMapOf<String, MutableList<String>>()
        db.rawQuery("SELECT page_id,name FROM page_alias ORDER BY created_at,name", null).use { cursor ->
            while (cursor.moveToNext()) {
                aliases.getOrPut(cursor.getString(0)) { mutableListOf() }.add(cursor.getString(1))
            }
        }
        return aliases
    }

    fun entityCatalog(db: SQLiteDatabase): EntityCatalog {
        val aliases = aliases(db)
        return EntityCatalog(db.rawQuery("SELECT id,name,description FROM page ORDER BY updated_at DESC,name",null).use { c ->
            buildList {
                while (c.moveToNext()) add(JournalPage(c.getString(0),c.getString(1),c.getString(2),
                    aliases=aliases[c.getString(0)].orEmpty()))
            }
        },com.locusable.admh.data.settings.CustomVocabulary::pronunciation)
    }

    fun pages(db: SQLiteDatabase, includeUnlinked: Boolean = false): List<JournalPage> {
        val aliases = aliases(db)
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

    fun transcriptLinks(db: SQLiteDatabase, ids: List<String>, pages: List<JournalPage>,
        sourceBlock: String? = null): Map<String, TranscriptLinks> = buildMap {
        if (ids.isEmpty()) return@buildMap
        val byId = pages.associateBy { it.id }
        for (batch in ids.chunked(500)) {
            val entries = mutableMapOf<String, MutableMap<String, String>>()
            val linked = mutableMapOf<String, MutableSet<JournalPage>>()
            val excluded = mutableMapOf<String, MutableSet<String>>()
            val included = mutableMapOf<String, MutableSet<String>>()
            db.rawQuery("""
                SELECT s.memory_id,b.id,b.title,l.page_id,l.origin FROM block_source s
                JOIN block b ON b.id=s.block_id
                LEFT JOIN block_page l ON l.block_id=b.id
                WHERE s.memory_id IN (${batch.joinToString(",") { "?" }}) ORDER BY s.memory_id,b.occurred_at,b.rowid
            """, batch.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val block = c.getString(1)
                    entries.getOrPut(id) { linkedMapOf() }[block] = c.getString(2)
                    val page = c.getString(3) ?: continue
                    val denied = c.getString(4) == "excluded"
                    if (!denied) byId[page]?.let { linked.getOrPut(block) { mutableSetOf() }.add(it) }
                    if (sourceBlock != null && sourceBlock != block) continue
                    val group = if (denied) excluded else included
                    group.getOrPut(id) { mutableSetOf() }.add(page)
                }
            }
            entries.forEach { (id, links) ->
                val titles = links.map { (block, title) -> block to title.journalText(linked[block].orEmpty().toList()) }
                put(id, TranscriptLinks(titles, excluded[id].orEmpty() - included[id].orEmpty()))
            }
        }
    }

    fun dayHeadings(db: SQLiteDatabase, day: MemoryDay): List<JournalHeading> = db.rawQuery("""
        SELECT id, occurred_at, title, parent_id FROM block
        WHERE occurred_at >= ? AND occurred_at < ? ORDER BY occurred_at, rowid
    """, arrayOf(day.start.toString(), day.end.toString())).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(JournalHeading(
                cursor.getString(0), cursor.getLong(1), cursor.getString(2), cursor.getString(3)))
        }
    }.let { headings ->
        val names = db.namesForBlocks(headings.map { it.id })
        headings.map { it.copy(title = it.title.journalText(names[it.id].orEmpty())) }
    }

    private const val plainTitle = "trim(replace(replace(b.title,'[[',''),']]',''))"
    private fun namesSubject(name: String) = """($plainTitle=$name COLLATE NOCASE OR (
        length($name)>1 AND instr($plainTitle,$name||'的')=1 AND length($plainTitle)>length($name)+1
        AND instr((SELECT name FROM journal_category WHERE id=c.category_id),substr($plainTitle,length($name)+2))>0))"""
    private val categorySubject = """coalesce((
        SELECT CASE WHEN count(DISTINCT p.id)=1 THEN min(p.name) END
        FROM block_page l JOIN page p ON p.id=l.page_id
        WHERE l.block_id=b.id AND l.origin!='excluded' AND (
            ${namesSubject("p.name")} OR EXISTS (SELECT 1 FROM page_alias a WHERE a.page_id=p.id AND ${namesSubject("a.name")}))
    ),$plainTitle) COLLATE NOCASE"""

    fun categoryCounts(db: SQLiteDatabase): Map<String,Pair<Int,Int>> =
        db.rawQuery("""SELECT c.category_id,count(*),count(DISTINCT $categorySubject)
            FROM block_category c JOIN block b ON b.id=c.block_id
            WHERE c.origin!='excluded' GROUP BY c.category_id""",null).use { rows ->
            buildMap { while (rows.moveToNext()) put(rows.getString(0),rows.getInt(1) to rows.getInt(2)) }
        }

    fun blocks(db: SQLiteDatabase, start: Long = 0, end: Long = Long.MAX_VALUE, page: String? = null,
        query: String = "", id: String? = null, parent: String? = null,
        limit: Int = 101, offset: Int = 0, ascending: Boolean = false, recordedOnly: Boolean = false,
        descendantOf: String? = null, kind: String? = null, rootsOnly: Boolean = false,
        selfOnly: Boolean = false, category: String? = null, latestPerSubject: Boolean = false,
        historyOf: JournalBlock? = null, totals: ((Int,Int) -> Unit)? = null): List<JournalBlock> {
        val args = mutableListOf(start.toString(),end.toString())
        val filter = buildString {
            if (kind != null) { require(kind in journalKinds); append(" AND b.kind=?"); args.add(kind) }
            if (category != null) {
                append(" AND c.category_id=? AND c.origin!='excluded'")
                args.add(category)
            }
            if (historyOf != null) {
                requireNotNull(category)
                append(""" AND $categorySubject=(SELECT $categorySubject FROM block b
                    JOIN block_category c ON c.block_id=b.id WHERE b.id=? AND c.category_id=? AND c.origin!='excluded')""")
                args.add(historyOf.id)
                args.add(category)
            }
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
                append(""" AND (instr(lower(b.title||' '||b.body),lower(?))>0 OR b.id IN
                    (SELECT block_id FROM block_page l JOIN page p ON p.id=l.page_id
                    WHERE l.origin!='excluded' AND instr(lower(p.name),lower(?))>0) OR b.id IN
                    (SELECT block_id FROM block_page l JOIN page_alias a ON a.page_id=l.page_id
                    WHERE l.origin!='excluded' AND instr(lower(a.name),lower(?))>0))""")
                args.add(query); args.add(query); args.add(query)
            }
        }
        val order = if (ascending) "ASC" else "DESC"
        val from = if (category == null) "block b" else "block b JOIN block_category c ON c.block_id=b.id"
        val where = "b.occurred_at>=? AND b.occurred_at<? $filter"
        if (totals != null) {
            val subjects = if (category == null) "0" else "count(DISTINCT $categorySubject)"
            db.rawQuery("SELECT count(*),$subjects FROM $from WHERE $where",args.toTypedArray()).use { c ->
                c.moveToFirst()
                totals(c.getInt(0),c.getInt(1))
            }
        }
        val selection = if (latestPerSubject) {
            require(category!=null)
            """b.id IN (SELECT id FROM (
                SELECT b.id,row_number() OVER (PARTITION BY $categorySubject
                    ORDER BY b.occurred_at DESC,b.rowid DESC) AS position
                FROM $from WHERE $where
            ) WHERE position=1)"""
        } else where
        return db.rawQuery("""SELECT b.id,b.occurred_at,b.kind,b.title,b.body,b.parent_id,b.done,b.revision,
            (SELECT group_concat(page_id) FROM block_page WHERE block_id=b.id AND origin!='excluded')
            FROM ${if (latestPerSubject) "block b" else from} WHERE $selection
            ORDER BY occurred_at $order,b.rowid $order LIMIT $limit OFFSET $offset""",args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(JournalBlock(c.getString(0),c.getLong(1),c.getString(2),
                    c.getString(3),c.getString(4),c.getString(5),c.getString(8)?.split(',')?.toSet().orEmpty(),
                    c.getInt(6)!=0,c.getInt(7)))
            }
        }
    }

    // A child may fall outside the agent's selection of recent and relevant records.
    fun childTitles(db: SQLiteDatabase, start: Long, end: Long): Map<String,List<String>> = db.rawQuery("""
        SELECT b.id,c.title FROM block b JOIN block c ON c.parent_id=b.id
        WHERE b.occurred_at>=? AND b.occurred_at<? AND b.parent_id IS NULL""",
        arrayOf(start.toString(),end.toString())).use { rows ->
        val titles = mutableMapOf<String,MutableList<String>>()
        while (rows.moveToNext()) titles.getOrPut(rows.getString(0)) { mutableListOf() }.add(rows.getString(1))
        titles
    }

    fun sourceCounts(db: SQLiteDatabase, blocks: List<JournalBlock>): Map<String, Int> = buildMap {
        for (batch in blocks.chunked(500)) {
            val marks = batch.joinToString(",") { "?" }
            db.rawQuery("""SELECT block_id, count(*) FROM block_source
                WHERE block_id IN ($marks) GROUP BY block_id""", batch.map { it.id }.toTypedArray()).use { rows ->
                while (rows.moveToNext()) put(rows.getString(0), rows.getInt(1))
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

    // Keep the source pending for its daily summary. Deleting the pending row clears the retry, too.
    suspend fun deferSegment(context: Context, id: String, reason: String, now: Long = System.currentTimeMillis()) {
        SessionStore.locked(context) { db ->
            db.execSQL("""INSERT OR REPLACE INTO journal_retry(memory_id,retry_at,reason)
                SELECT memory_id,?,? FROM journal_pending WHERE memory_id=?""",
                arrayOf<Any>(now + JournalWork.RETRY_MILLIS, reason, id))
        }
    }

    fun pending(db: SQLiteDatabase, cutoff: Long, limit: Int, now: Long = System.currentTimeMillis()): List<MemorySegment> = db.rawQuery("""
        SELECT p.memory_id,r.retry_at,m.ended_at FROM journal_pending p JOIN ambient_memory m ON m.id=p.memory_id
        LEFT JOIN journal_retry r ON r.memory_id=p.memory_id
        WHERE p.started_at<=? ORDER BY p.started_at,p.memory_id LIMIT ?""",
        arrayOf(cutoff.toString(),limit.toString())).use {
        val zone = ZoneId.systemDefault()
        buildList<MemorySegment> {
            var size = 0
            while (it.moveToNext()) {
                // A blocked row ends the ready prefix. Never filter it out before ordering.
                val retry = !it.isNull(1)
                if (it.getLong(2) > cutoff || (retry && (isNotEmpty() || it.getLong(1) > now))) break
                val row = MemoryStore.read(db,it.getString(0)) ?: break
                if (isNotEmpty() && (size + row.text.length > 12000 ||
                    Instant.ofEpochMilli(first().startedAt).atZone(zone).toLocalDate() !=
                    Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDate())) break
                add(row)
                if (retry) break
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
        require(draft.title.isNotBlank() && draft.kind in journalKinds)

        val title = draft.title
        val body = draft.body
        val id = old?.id ?: newId ?: UUID.randomUUID().toString()
        if (old == null) execSQL("INSERT INTO block(id,occurred_at,kind,title,body,parent_id) VALUES(?,?,?,?,?,?)",
            arrayOf<Any?>(id,at,draft.kind,title,body,parent))
        else {
            val values = android.content.ContentValues().apply {
                put("title",title); put("body",body); put("kind",draft.kind)
                put("revision",old.revision+1)
                if (draft.kind != "todo") put("done",0)
            }
            check(update("block",values,"id=? AND revision=?",arrayOf(id,old.revision.toString())) == 1)
            if (!automatic) invalidateSummary(old.at)
            if (!automatic) execSQL("DELETE FROM block_page WHERE block_id=? AND origin IN ('name','inline')",arrayOf(id))
        }
        if (!automatic) for (name in draft.inlineNames()) {
            val pageId = ensurePage(name)
            execSQL("INSERT OR IGNORE INTO block_page(block_id,page_id,origin) VALUES(?,?,'inline')",arrayOf(id,pageId))
        }
        for (page in draft.pages) {
            if (automatic) execSQL("INSERT OR IGNORE INTO block_page VALUES(?,?,'agent')",arrayOf(id,page))
            else execSQL("""INSERT INTO block_page VALUES(?,?,'agent')
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin='agent' WHERE block_page.origin IN ('name','inline')""",
                arrayOf(id,page))
        }
        if (!automatic) {
            val content = entityText(listOf(title,body).joinToString("\n"))
            val matches = rawQuery("SELECT id,name FROM page UNION ALL SELECT page_id,name FROM page_alias",null).use { rows ->
                buildSet {
                    while (rows.moveToNext()) if (mentionsEntity(content,rows.getString(1))) add(rows.getString(0))
                }
            }
            for (page in matches) execSQL("INSERT OR IGNORE INTO block_page VALUES(?,?,'name')",arrayOf(id,page))
        }
        for (category in draft.categories) execSQL("INSERT OR IGNORE INTO block_category VALUES(?,?,'agent')",arrayOf(id,category))
        for (source in draft.sources) execSQL("INSERT OR IGNORE INTO block_source VALUES(?,?)",arrayOf(id,source))
        execSQL("UPDATE ambient_memory SET low_info=0 WHERE id IN (SELECT memory_id FROM block_source WHERE block_id=?)",arrayOf(id))
        id
    }

    private fun EntryDraft.inlineNames() = reference.findAll(listOf(title,body).joinToString(" "))
        .map { it.groupValues[1].trim() }.filter(String::isNotEmpty).distinct()

    private fun <T> SQLiteDatabase.recordDrafts(context: Context, affected: Set<String>, drafts: Collection<EntryDraft>,
        label: String, dangerous: Boolean, save: () -> T): T {
        // Reserve IDs before taking the undo snapshot. Existing pages and aliases are not owned by this edit.
        val created = drafts.asSequence().flatMap { it.inlineNames() }.distinct()
            .filter { pageIdByName(it) == null }.associateWith { UUID.randomUUID().toString() }
        val scope = ChangeScope(affected,created.values.toSet())
        return JournalHistory.record(context,this,scope,label,dangerous) {
            for ((name,id) in created) ensurePage(name,id)
            save()
        }
    }

    suspend fun saveBlock(context: Context, old: JournalBlock?, at: Long, draft: EntryDraft, parent: String?,
        historyLabel: String? = null, onCommit: SQLiteDatabase.(String) -> Unit = {}) = write(context) {
        if (historyLabel == null) return@write put(this,old,at,draft,parent).also { onCommit(it) }
        val id = old?.id ?: UUID.randomUUID().toString()
        recordDrafts(context,setOf(id),listOf(draft),historyLabel,old == null) {
            put(this,old,at,draft,parent,newId=id)
        }.also { onCommit(it) }
    }

    private fun SQLiteDatabase.deleteEntry(old: JournalBlock) {
        check(delete("block","id=? AND revision=?",arrayOf(old.id,old.revision.toString()))==1)
        invalidateSummary(old.at)
    }

    internal fun SQLiteDatabase.invalidateSummary(at: Long) {
        execSQL("DELETE FROM journal_summary WHERE day_start<=? AND day_end>?",arrayOf(at,at))
        execSQL("INSERT OR IGNORE INTO journal_dirty VALUES(?)", arrayOf(at))
    }

    suspend fun applyChanges(context: Context, changes: List<JournalChange>, label: String = changes.joinToString { it.original.title },
        onCommit: SQLiteDatabase.(List<String>) -> Unit = {}) = write(context) {
        require(changes.isNotEmpty() && changes.map { it.original.id }.distinct().size==changes.size)
        val affected = changes.mapTo(mutableSetOf()) { it.original.id }
        val drafts = changes.mapNotNull { (old,title,body) ->
            if (title == null) return@mapNotNull null
            require(title.length in 1..4000)
            check(blocks(this,id=old.id).singleOrNull() == old) { "日记已变化，请重新核对" }
            old to EntryDraft(title,body,old.kind)
        }.toMap()
        for ((old,title) in changes) if (title == null) {
            blocks(this,parent=old.id,limit=Int.MAX_VALUE).mapTo(affected) { it.id }
        }
        recordDrafts(context,affected,drafts.values,label,changes.isDangerous) {
            for ((old,title) in changes) {
                if (title == null) deleteEntry(old)
                else put(this,old,old.at,drafts.getValue(old),old.parent)
            }
            changes.filter { it.newTitle!=null }.map { it.original.id }
        }.also { onCommit(it) }
    }

    suspend fun complete(context: Context, block: JournalBlock) =
        toggleTask(context, block.id, block.revision, block.done)

    suspend fun toggleTask(context: Context, id: String, revision: Int, wasDone: Boolean) = write(context) {
        val values = android.content.ContentValues().apply {
            put("done", if (wasDone) 0 else 1)
            put("revision", revision + 1)
        }
        check(update("block", values, "id=? AND kind='todo' AND revision=? AND done=?",
            arrayOf(id, revision.toString(), if (wasDone) "1" else "0")) == 1)
    }

    fun linkCounts(db: SQLiteDatabase, blocks: List<JournalBlock>): Map<String, JournalLinkCounts> = buildMap {
        for (batch in blocks.chunked(500)) {
            val marks = batch.joinToString(",") { "?" }
            // Match linkedEntries: either direction, one count per distinct peer, including other days.
            db.rawQuery("""SELECT b.id, sum(peer.occurred_at<b.occurred_at),
                sum(peer.occurred_at=b.occurred_at), sum(peer.occurred_at>b.occurred_at)
                FROM block b JOIN block peer ON peer.id IN (
                    SELECT target FROM block_reference WHERE source=b.id
                    UNION ALL SELECT source FROM block_reference WHERE target=b.id
                ) WHERE b.id IN ($marks) GROUP BY b.id""", batch.map { it.id }.toTypedArray()).use { rows ->
                while (rows.moveToNext()) {
                    put(rows.getString(0), JournalLinkCounts(rows.getInt(1), rows.getInt(2), rows.getInt(3)))
                }
            }
        }
    }

    fun linkedEntries(db: SQLiteDatabase, id: String): List<LinkedEntry> =
        db.rawQuery("""SELECT id,title,occurred_at FROM block WHERE id IN (
            SELECT target FROM block_reference WHERE source=?
            UNION ALL SELECT source FROM block_reference WHERE target=?
        ) ORDER BY occurred_at,rowid""",arrayOf(id,id)).use { rows ->
            buildList { while (rows.moveToNext()) add(LinkedEntry(rows.getString(0),rows.getString(1),rows.getLong(2))) }
        }.let { entries ->
            val names = db.namesForBlocks(entries.map { it.id })
            entries.map { it.copy(title = it.title.journalText(names[it.id].orEmpty())) }
        }

    fun related(db: SQLiteDatabase, id: String, incoming: Boolean, limit: Int = Int.MAX_VALUE,
        offset: Int = 0): Map<String,String> {
        val (from,to) = if (incoming) "target" to "source" else "source" to "target"
        return db.rawQuery("""SELECT b.id,b.title FROM block_reference r JOIN block b ON b.id=r.$to
            WHERE r.$from=? ORDER BY b.occurred_at DESC,b.id LIMIT ? OFFSET ?""",
            arrayOf(id,limit.toString(),offset.toString())).use { rows ->
            buildMap { while (rows.moveToNext()) put(rows.getString(0),rows.getString(1)) }
        }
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

    internal fun SQLiteDatabase.ensurePage(name: String, newId: String? = null): String {
        pageIdByName(name)?.let { return it }
        val id = newId ?: UUID.randomUUID().toString()
        execSQL("INSERT INTO page(id,name,description,updated_at) VALUES(?,?,?,?)",
            arrayOf<Any>(id, name, "", System.currentTimeMillis()))
        return id
    }

    fun searchNames(db: SQLiteDatabase, query: String): List<String> {
        if (query.isBlank()) return listOf(query)
        val id = db.pageIdByName(query) ?: return listOf(query)
        return db.rawQuery("SELECT name FROM page WHERE id=? UNION ALL SELECT name FROM page_alias WHERE page_id=?",
            arrayOf(id,id)).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
    }

    internal fun SQLiteDatabase.inheritPages(parent: String) {
        execSQL("""INSERT OR IGNORE INTO block_page(block_id,page_id,origin)
                SELECT ?,l.page_id,'agent' FROM block b JOIN block_page l ON l.block_id=b.id
                WHERE b.parent_id=? GROUP BY l.page_id HAVING max(l.origin='excluded')=0""",arrayOf(parent,parent))
    }

    suspend fun commit(context: Context, rows: List<MemorySegment>, drafts: List<EntryDraft>,
        pageDescriptions: Map<String, String> = emptyMap(), expected: EntityCatalog? = null,
        categories: List<JournalCategory>? = null) = write(context) {
        // A late insertion while the model was running invalidates this prefix.
        val head = rawQuery("SELECT memory_id FROM journal_pending ORDER BY started_at,memory_id LIMIT ?",
            arrayOf(rows.size.toString())).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        check(head == rows.map { it.id }) { "Journal input changed" }
        val used = drafts.flatMapTo(hashSetOf()) { it.sources }
        for (row in rows) if (row.id !in used)
            execSQL("""INSERT OR IGNORE INTO journal_skipped SELECT ?
                WHERE NOT EXISTS (SELECT 1 FROM block_source WHERE memory_id=?)""", arrayOf(row.id,row.id))
        if (categories != null) check(JournalCategories.list(this) == categories)
        val sources = rows.associateBy { it.id }
        for (row in rows) {
            val current = checkNotNull(MemoryStore.read(this, row.id))
            check(current.text == row.text && current.speaker.status == row.speaker.status &&
                current.speaker.id == row.speaker.id && current.speakerIsSelf == row.speakerIsSelf)
            check(delete("journal_pending","memory_id=?",arrayOf(row.id)) == 1)
        }
        // A delayed transcript can arrive after a daily summary was saved. Only
        // invalidate a current summary whose actual input window changed. Archived
        // snapshots still require the user's explicit regeneration request.
        val zone = ZoneId.systemDefault()
        drafts.flatMap { it.sources }.minOfOrNull { sources.getValue(it).startedAt }
            ?.let { invalidateCurrentSummary(it) }
        val continued = drafts.mapNotNull { it.existingRoot }.distinctBy { it.id }
        val prior = drafts.flatMap { it.priorTopics }
        if (prior.isNotEmpty() || continued.isNotEmpty()) {
            val start = rows.minOf { it.startedAt }
            val day = MemoryDay(Instant.ofEpochMilli(start).atZone(zone).toLocalDate(),zone)
            val grouped = childTitles(this,day.start,start + 1)
            check(prior.none { it.id in grouped })
            for (draft in drafts) draft.existingRoot?.let { root ->
                check((grouped[root.id] ?: listOf(root.title)).none { it.trim().equals(draft.title.trim(),ignoreCase=true) })
            }
            check(prior.distinctBy { it.id }.size == prior.size)
            for (old in prior + continued) {
                check(old.kind == "note" && old.parent == null &&
                    blocks(this,day.start,start + 1,id=old.id,recordedOnly=true).singleOrNull() == old)
            }
        }
        val entities = EntityBatch(context,this,rows,expected,drafts.flatMap { it.entities },
            drafts.flatMap { it.newPages + it.people })
        val ids = mutableListOf<String>()
        val touched = mutableMapOf<String,Long>()
        for (draft in drafts) {
            val evidence = draft.sources.map { sources.getValue(it) }
            val at = minOf(evidence.minOf { it.startedAt },draft.priorTopics.minOfOrNull { it.at } ?: Long.MAX_VALUE)
            val parent = if (draft.parentIndex < 0) draft.existingRoot?.id else ids[draft.parentIndex]
            val pages = entities.resolve(draft.sources,draft.people,draft.entities,draft.pages,
                draft.mergeInto?.id,newPages=draft.newPages)
            val entry = draft.forCommit().copy(pages=pages,
                sources=draft.sources + draft.priorTopics.flatMap { sourceIds(this,it.id) })
            val blockId = put(this, draft.mergeInto, at, entry, parent, true)
            val latest = evidence.maxOf { it.startedAt }
            for (page in pages) touched[page] = maxOf(touched[page] ?: Long.MIN_VALUE,latest)
            val existingParent = draft.existingRoot?.id ?: draft.mergeInto?.parent
            if (existingParent != null) {
                for (source in draft.sources) execSQL("INSERT OR IGNORE INTO block_source VALUES(?,?)",
                    arrayOf(existingParent,source))
                inheritPages(existingParent)
            }
            ids.add(blockId)
        }
        // A shared parent must not undo a child's explicit exclusion on the original transcript.
        for (index in drafts.map { it.parentIndex }.filter { it >= 0 }.distinct()) {
            val parent = ids[index]
            for (old in drafts[index].priorTopics) {
                execSQL("UPDATE block SET parent_id=?,revision=revision+1 WHERE id=?",arrayOf(parent,old.id))
            }
            inheritPages(parent)
        }
        for ((name, description) in pageDescriptions) {
            val text = description.trim()
            if (text.isNotEmpty()) {
                pageIdByName(name)?.let { pageId ->
                    val latest = touched[pageId] ?: return@let
                    if (!entities.descriptionUnchanged(pageId)) return@let
                    execSQL("""UPDATE page SET description=? WHERE id=? AND (description='' OR NOT EXISTS
                        (SELECT 1 FROM block_page l JOIN block b ON b.id=l.block_id
                         WHERE l.page_id=page.id AND l.origin!='excluded' AND b.occurred_at>?))""",
                        arrayOf<Any>(text,pageId,latest))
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
        saveMessage(this,user,text,links,steps)
        Unit
    }

    // A committed chat action and its local receipt must survive process death together.
    internal fun saveMessage(db: SQLiteDatabase, user: Boolean, text: String, links: List<String>,
        steps: List<String>, replyId: Long? = null): Long {
        check(db.inTransaction())
        val values = android.content.ContentValues().apply {
            put("content",text)
            put("links",links.joinToString(","))
            put("steps",steps.joinToString("\n") { it.replace('\n',' ') })
        }
        if (replyId != null) {
            check(!user && db.update("journal_chat",values,"id=? AND user=0",arrayOf(replyId.toString())) == 1)
            return replyId
        }
        values.put("user",if (user) 1 else 0)
        values.put("created_at",System.currentTimeMillis())
        return db.insertOrThrow("journal_chat",null,values)
    }

    suspend fun requestSummaryRefresh(context: Context, day: MemoryDay) = write(context, index = false) {
        execSQL("""INSERT OR IGNORE INTO journal_dirty
            SELECT day_start FROM journal_snapshot WHERE day_start=?""", arrayOf(day.start))
    }

    suspend fun summary(context: Context, day: MemoryDay, snapshot: List<JournalBlock>, text: String) = write(context) {
        val boundary = day.summaryTime.toInstant().toEpochMilli()
        if (rawQuery("SELECT 1 FROM journal_pending WHERE started_at<? LIMIT 1",
                arrayOf(boundary.toString())).use { it.moveToFirst() }) return@write false
        if (rawQuery("SELECT 1 FROM journal_dirty WHERE occurred_at<? LIMIT 1",
                arrayOf(day.start.toString())).use { it.moveToFirst() }) return@write false
        val current = blocks(this,day.start,boundary,limit=Int.MAX_VALUE,ascending=true)
        val revisions = current.associate { it.id to it.revision }
        if (current.size != snapshot.size || snapshot.any { revisions[it.id] != it.revision }) return@write false
        JournalWork.success(this,"day/${day.start}")
        execSQL("INSERT OR REPLACE INTO journal_summary VALUES(?,?,?)",arrayOf<Any>(day.start,day.end,text))
        execSQL("DELETE FROM journal_dirty WHERE occurred_at>=? AND occurred_at<?",arrayOf(day.start,day.end))
        true
    }

    suspend fun clear(context: Context) = write(context, index = false) { delete("journal_chat",null,null); true }
}
