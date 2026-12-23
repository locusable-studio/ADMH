package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.memory.MemorySegment

internal fun SQLiteDatabase.createJournalEvents() {
    execSQL("""CREATE TABLE IF NOT EXISTS journal_aspect(
        block_id TEXT PRIMARY KEY NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        name TEXT NOT NULL, revision INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE IF NOT EXISTS journal_fact(
        id INTEGER PRIMARY KEY, block_id TEXT NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        at INTEGER NOT NULL, content TEXT NOT NULL, action TEXT NOT NULL, evidence TEXT NOT NULL)""")
    execSQL("CREATE INDEX IF NOT EXISTS journal_fact_time ON journal_fact(block_id,at,id)")
    execSQL("""CREATE TABLE IF NOT EXISTS journal_carry(
        memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE)""")
    execSQL("""CREATE TABLE IF NOT EXISTS journal_audio_wait(
        memory_id TEXT PRIMARY KEY NOT NULL REFERENCES journal_pending(memory_id) ON DELETE CASCADE)""")
}

internal data class PriorValue(val source: String, val at: Long, val text: String)

internal data class EventChange(
    val group: Int? = null,
    val resumeTopic: Int? = null,
    val aspect: String = "",
    val overview: String = "",
    val eventTitle: String = "",
    val replace: Boolean = false,
    val links: List<JournalBlock> = emptyList(),
    val topicNumbers: Set<Int> = emptySet(),
    val linkedTopics: Set<Int> = emptySet(),
    val previous: List<PriorValue> = emptyList(),
)

internal data class EventBatch(
    val carried: List<MemorySegment> = emptyList(),
    val hold: Set<String> = emptySet(),
    val families: Map<String,List<JournalBlock>> = emptyMap(),
    val memberships: Map<String,Map<String,String>>? = null,
)

internal data class AspectState(val name: String, val editable: Boolean)

// An unmodified recorded entry created before aspect tracking may be extended, never replaced.
internal fun JournalBlock.allowsExtraction(state: AspectState?): Boolean =
    state?.editable ?: (revision == 0)

internal val EntryDraft.existingEventId: String?
    get() = existingRoot?.id ?: mergeInto?.parent ?: mergeInto?.id

internal data class JournalBoundary(val resumable: Set<String>, val intervening: List<String>)

internal object JournalEvents {
    const val GAP_MILLIS = 10 * 60_000L

    // Walk backwards to the last filed passage, independently of semantic recall and its token budget.
    fun boundary(db: SQLiteDatabase, first: MemorySegment): JournalBoundary {
        val start = com.locusable.admh.domain.memory.journalInterval(first.startedAt).first
        val at = first.startedAt.toString()
        val intervening = mutableListOf<String>()
        val roots = mutableSetOf<String>()
        val owners = mutableSetOf<String>()
        var last: String? = null
        db.rawQuery("""SELECT m.record_key,b.record_key,b.parent_id FROM ambient_memory m
            LEFT JOIN block_source s ON s.memory_id=m.record_key
            LEFT JOIN block b ON b.record_key=s.block_id
            WHERE m.started_at BETWEEN ? AND ? AND (m.started_at<? OR m.record_key<=?)
            AND m.low_info=0 AND m.ended_at>?
            ORDER BY m.started_at DESC,m.record_key DESC""",
            arrayOf(start.toString(),at,at,first.id,(first.startedAt-GAP_MILLIS).toString())).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                if (last != null && id != last) break
                if (rows.isNull(1)) {
                    if (id != first.id) intervening.add(id)
                    if (intervening.size > JournalWork.BATCH_LIMIT) break
                } else {
                    last = id
                    val owner = rows.getString(1)
                    owners.add(owner)
                    roots.add(rows.getString(2) ?: owner)
                }
            }
        }
        val allowed = if (roots.size == 1) owners + roots else emptySet()
        return JournalBoundary(allowed,intervening.asReversed())
    }

    fun continuousPrefix(rows: List<MemorySegment>, previousEnd: Long? = null): Int {
        var end = previousEnd
        for ((index,row) in rows.withIndex()) {
            if (end != null && row.startedAt - end >= GAP_MILLIS) return index
            if (end == null || row.endedAt > end) end = row.endedAt
        }
        return rows.size
    }

    // Group only the evidence assigned to each event. Other speech cannot keep it open.
    fun validateContinuity(drafts: List<EntryDraft>, sources: Map<String,MemorySegment>, lastEnd: (String) -> Long?) {
        val newEvents = mutableMapOf<Int,MutableSet<String>>()
        val updates = mutableMapOf<String,MutableSet<String>>()
        for ((index,draft) in drafts.withIndex()) {
            val root = draft.existingEventId
            val ids = if (root != null) updates.getOrPut(root) { mutableSetOf() }
                else newEvents.getOrPut(if (draft.parentIndex < 0) index else draft.parentIndex) { mutableSetOf() }
            ids.addAll(draft.sources)
        }
        fun validate(ids: Set<String>, previousEnd: Long?) {
            val rows = ids.map(sources::getValue).sortedBy { it.startedAt }
            require(continuousPrefix(rows,previousEnd) == rows.size) {
                "同一事件的直接原文间隔已满 10 分钟，请分开记录，有直接前文用 related 关联"
            }
        }
        for (ids in newEvents.values) validate(ids,null)
        for ((root,ids) in updates) validate(ids,requireNotNull(lastEnd(root)) { "缺少原事件的直接原文，请单独记录" })

        // Parent summaries duplicate the children's evidence. A single passage can support several topics.
        val parents = drafts.mapNotNullTo(hashSetOf()) { it.parentIndex.takeIf { index -> index >= 0 } }
        val topics = drafts.indices.filterNot { it in parents }
        val order = sources.values.sortedWith(compareBy({ it.startedAt },{ it.id }))
        fun <T> consecutive(initial: Set<T>, members: (String) -> Set<T>) {
            var active = initial
            val closed = mutableSetOf<T>()
            for (row in order) {
                val current = members(row.id)
                if (current.isEmpty()) continue
                require(current.none { it in closed }) {
                    "中间已有其他事件或议题，不能跨过它合并。请按原文顺序分开记录，有直接前文用 related 关联"
                }
                closed.addAll(active - current)
                active = current
            }
        }
        consecutive(updates.keys) { id ->
            buildSet {
                for ((root,ids) in updates) if (id in ids) add(root)
                for ((index,ids) in newEvents) if (id in ids) add("new/$index")
            }
        }
        consecutive(topics.filterTo(mutableSetOf()) { drafts[it].mergeInto != null }) { id ->
            topics.filterTo(mutableSetOf()) { id in drafts[it].sources }
        }
    }

    fun state(db: SQLiteDatabase, block: JournalBlock): AspectState? =
        db.rawQuery("SELECT name,revision FROM journal_aspect WHERE block_id=?",arrayOf(block.id)).use {
            if (it.moveToFirst()) AspectState(it.getString(0),it.getInt(1)==block.revision) else null
        }

    fun history(db: SQLiteDatabase, id: String) = JournalFacts.history(db,id)

    fun carried(db: SQLiteDatabase, start: Long, first: MemorySegment): List<MemorySegment> =
        db.rawQuery("""SELECT m.record_key FROM journal_carry c JOIN ambient_memory m ON m.record_key=c.memory_id
            WHERE m.low_info=0 AND m.started_at>=? AND m.ended_at<=? AND m.started_at<?
            AND NOT EXISTS(SELECT 1 FROM journal_pending p WHERE p.memory_id=c.memory_id)
            AND NOT EXISTS(SELECT 1 FROM block_source s WHERE s.memory_id=c.memory_id)
            ORDER BY m.started_at DESC,m.record_key DESC LIMIT 6""",
            arrayOf(start.toString(),first.startedAt.toString(),first.startedAt.toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) MemoryStore.readForAi(db,cursor.getString(0))?.let(::add)
            }.asReversed().filter { first.startedAt - it.endedAt < GAP_MILLIS }
        }

    fun managed(db: SQLiteDatabase, id: String, name: String) {
        db.execSQL("""INSERT INTO journal_aspect(block_id,name,revision)
            SELECT record_key,?,revision FROM block WHERE record_key=?
            ON CONFLICT(block_id) DO UPDATE SET name=excluded.name,revision=excluded.revision""",arrayOf(name,id))
    }

    private const val descendants = """WITH RECURSIVE members(record_key) AS (
        SELECT record_key FROM block WHERE parent_id=?
        UNION SELECT b.record_key FROM block b JOIN members m ON m.record_key=b.parent_id
    )"""

    // A pre-aspect parent can still be an independent note, even after other notes were attached.
    private fun hasOwnEvidence(db: SQLiteDatabase, root: String) = db.rawQuery("""
        $descendants SELECT memory_id FROM block_source WHERE block_id=?
        EXCEPT SELECT s.memory_id FROM block_source s JOIN members m ON m.record_key=s.block_id
        LIMIT 1""",arrayOf(root,root)).use { it.moveToFirst() }

    fun expand(db: SQLiteDatabase, root: JournalBlock): String? = with(db) {
        val saved = state(this,root)
        if (root.parent != null || root.kind != "note" || !root.allowsExtraction(saved)) return null
        if (JournalStore.blocks(this,parent=root.id,limit=1).isNotEmpty() &&
            (saved != null || !hasOwnEvidence(this,root.id) || JournalStore.aiSourceIds(this,root.id).isEmpty())) return null
        val categorized = JournalCategories.links(this,listOf(root.id))[root.id]?.containsValue("agent") == true
        val name = if (categorized) root.title else saved?.name?.takeIf { it.isNotBlank() } ?: root.title
        JournalFacts.preserve(this,root)
        val id = JournalStore.put(this,null,root.at,EntryDraft(name,root.body.ifBlank { root.title }),root.id,automatic=true)
        execSQL("INSERT INTO block_source(block_id,memory_id) SELECT ?,memory_id FROM block_source WHERE block_id=?",arrayOf(id,root.id))
        execSQL("""INSERT INTO block_page(block_id,page_id,origin) SELECT ?,page_id,origin FROM block_page
            WHERE block_id=? AND origin IN ('agent','excluded')""",arrayOf(id,root.id))
        execSQL("""INSERT INTO block_category(block_id,category_id,origin) SELECT ?,category_id,origin FROM block_category
            WHERE block_id=? AND origin IN ('agent','excluded')""",arrayOf(id,root.id))
        execSQL("DELETE FROM block_category WHERE block_id=? AND origin='agent'",arrayOf(root.id))
        execSQL("UPDATE journal_fact SET block_id=? WHERE block_id=?",arrayOf(id,root.id))
        managed(this,id,name)
        managed(this,root.id,"")
        id
    }

    fun checkFamily(db: SQLiteDatabase, root: String, expected: List<JournalBlock>) {
        val current = JournalStore.blocks(db,id=root) + JournalStore.blocks(db,descendantOf=root,limit=Int.MAX_VALUE)
        check(current == expected) { "Event changed during extraction" }
    }

    fun managedParent(db: SQLiteDatabase, parent: String?): String? {
        val root = parent?.let { JournalStore.blocks(db,id=it).singleOrNull() } ?: return null
        if (root.parent != null) return null
        val saved = state(db,root) ?: return null
        return parent.takeIf { saved.editable && saved.name.isEmpty() }
    }

    fun refreshEdited(db: SQLiteDatabase, parent: String) {
        if (managedParent(db,parent) == null) return
        val root = JournalStore.blocks(db,id=parent).single()
        db.execSQL("""$descendants DELETE FROM block_source WHERE block_id=? AND memory_id NOT IN (
            SELECT s.memory_id FROM block_source s JOIN members m ON m.record_key=s.block_id)""",arrayOf(parent,parent))
        if (JournalStore.blocks(db,parent=parent,limit=1).isEmpty()) {
            db.execSQL("UPDATE block SET body='',revision=revision+1 WHERE record_key=?",arrayOf(parent))
            managed(db,parent,"")
        } else {
            refresh(db,parent,listOf(EventChange()))
        }
        with(JournalStore) { db.invalidateSummary(root.at) }
    }

    fun refresh(db: SQLiteDatabase, id: String, changes: List<EventChange>) {
        val root = JournalStore.blocks(db,id=id).single()
        if (root.parent != null || !root.allowsExtraction(state(db,root))) return
        if (JournalStore.blocks(db,parent=id,limit=1).isEmpty()) return
        // A summary and its citations are projected from the same snapshot, even if the wording didn't change.
        db.execSQL("""$descendants INSERT OR IGNORE INTO block_source(block_id,memory_id)
            SELECT ?,s.memory_id FROM block_source s JOIN members m ON m.record_key=s.block_id""",arrayOf(id,id))
        if (changes.isEmpty()) return
        val overview = changes.asReversed().firstNotNullOfOrNull { it.overview.takeIf(String::isNotBlank) }
        val title = changes.asReversed().firstNotNullOfOrNull { it.eventTitle.takeIf(String::isNotBlank) } ?: root.title
        // A local edit or out-of-order correction invalidates only a generated overview.
        val body = overview ?: if (managedParent(db,id) != null) "" else root.body
        if (title == root.title && body == root.body) return
        db.execSQL("UPDATE block SET title=?,body=?,revision=revision+1 WHERE record_key=?",arrayOf(title,body,id))
        managed(db,id,"")
    }

    fun record(db: SQLiteDatabase, id: String, draft: EntryDraft, at: Long, name: String) {
        managed(db,id,name)
        JournalFacts.record(db,id,draft,at)
    }

    fun finish(db: SQLiteDatabase, prefix: List<MemorySegment>, batch: EventBatch,
        touched: Set<String>) {
        // Keep unfinished evidence through unrelated turns. It is consumed only by a real citation.
        db.execSQL("""DELETE FROM journal_carry WHERE EXISTS
            (SELECT 1 FROM block_source s WHERE s.memory_id=journal_carry.memory_id)""")
        for (id in prefix.map { it.id }) {
            db.delete("journal_carry","memory_id=?",arrayOf(id))
        }
        for (id in batch.hold) {
            db.execSQL("""INSERT OR IGNORE INTO journal_carry(memory_id) SELECT memory_id FROM journal_skipped
                WHERE memory_id=?""",arrayOf(id))
        }
        db.execSQL("""DELETE FROM journal_carry WHERE memory_id NOT IN
            (SELECT c.memory_id FROM journal_carry c JOIN ambient_memory m ON m.record_key=c.memory_id
             ORDER BY m.started_at DESC,c.memory_id DESC LIMIT 6)""")
        // Automatic relationships have already been resolved in this extraction.
        for (id in touched) db.delete("block_link_pending","block_id=?",arrayOf(id))
    }
}
