package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.update

internal const val REVIEW_IDLE_MS = 5 * 60_000L

internal fun SQLiteDatabase.createEventReview() {
    execSQL("""CREATE TABLE IF NOT EXISTS event_review(root_id TEXT PRIMARY KEY NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        first_at INTEGER NOT NULL,last_at INTEGER NOT NULL,from_at INTEGER NOT NULL,through_at INTEGER NOT NULL)""")
    execSQL("CREATE INDEX IF NOT EXISTS event_review_time ON event_review(first_at)")
}

internal fun SQLiteDatabase.queueReview(id: String, evidence: List<MemorySegment>, rows: List<MemorySegment>) {
    val first = evidence.minOf { it.startedAt }
    val last = evidence.maxOf { it.endedAt }
    val from = rows.first { it.startedAt >= first - 90_000 }.startedAt
    val through = rows.last { it.startedAt <= last + 90_000 }.startedAt
    execSQL("""WITH RECURSIVE chain(id,parent_id,kind) AS (
        SELECT id,parent_id,kind FROM block WHERE id=?
        UNION SELECT b.id,b.parent_id,b.kind FROM block b JOIN chain c ON b.id=c.parent_id
    ) INSERT INTO event_review SELECT id,?,?,?,? FROM chain WHERE parent_id IS NULL AND kind='note'
        ON CONFLICT(root_id) DO UPDATE SET first_at=min(first_at,excluded.first_at),
        last_at=max(last_at,excluded.last_at),from_at=min(from_at,excluded.from_at),
        through_at=max(through_at,excluded.through_at)""", arrayOf<Any>(id,first,last,from,through))
}

internal fun SQLiteDatabase.pendingReviewRoot(id: String): String? = rawQuery("""
    WITH RECURSIVE chain(id,parent_id) AS (
        SELECT id,parent_id FROM block WHERE id=?
        UNION SELECT b.id,b.parent_id FROM block b JOIN chain c ON b.id=c.parent_id
    ) SELECT root_id FROM event_review WHERE root_id IN (SELECT id FROM chain WHERE parent_id IS NULL)
""",arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) else null }

internal data class ReviewRange(val id: String, val first: Long, val last: Long, val from: Long, val through: Long)
internal data class ReviewSnapshot(
    val ranges: List<ReviewRange>, val blocks: List<JournalBlock>,
    val sources: Map<String,Set<String>>, val rows: List<MemorySegment>,
    val excluded: Map<String,Set<String>> = emptyMap(),
    val edits: Map<String,EditedText> = emptyMap(),
    val categories: List<JournalCategory> = emptyList(),
    val categoryLinks: Map<String,Map<String,String>> = emptyMap(),
)
internal data class ReviewedTopic(val title: String, val body: String, val sources: Set<String>,
    val people: Set<String> = emptySet(), val entities: List<EntityDecision> = emptyList(),
    val categories: Set<String> = emptySet())
internal data class ReviewedEvent(val roots: List<String>, val title: String, val body: String,
    val topics: List<ReviewedTopic>, val people: Set<String> = emptySet(), val entities: List<EntityDecision> = emptyList(),
    val categories: Set<String> = emptySet())

internal object EventReviewStore {
    fun next(db: SQLiteDatabase, cutoff: Long = Long.MAX_VALUE): List<ReviewRange> = db.rawQuery(
        "SELECT root_id,first_at,last_at,from_at,through_at FROM event_review ORDER BY last_at,first_at,root_id",null
    ).use { c ->
        val ranges = mutableListOf<ReviewRange>()
        val zone = ZoneId.systemDefault()
        while (c.moveToNext() && ranges.size < 12) {
            val range = ReviewRange(c.getString(0),c.getLong(1),c.getLong(2),c.getLong(3),c.getLong(4))
            val anchor = ranges.firstOrNull()
            if (anchor != null) {
                if (range.first > anchor.last + REVIEW_IDLE_MS) break
                if (Instant.ofEpochMilli(range.first).atZone(zone).toLocalDate() !=
                    Instant.ofEpochMilli(anchor.first).atZone(zone).toLocalDate()) continue
                val sameBatch = range.from <= anchor.through && range.through >= anchor.from &&
                    range.last - anchor.last <= 10_000
                if (!sameBatch && range.last + REVIEW_IDLE_MS > cutoff) continue
            }
            ranges.add(range)
        }
        ranges
    }

    fun snapshot(db: SQLiteDatabase, ranges: List<ReviewRange>): ReviewSnapshot {
        val blocks = mutableListOf<JournalBlock>()
        val queue = ArrayDeque(ranges.map { JournalStore.blocks(db,id=it.id).single() })
        while (queue.isNotEmpty()) {
            val block = queue.removeFirst()
            blocks.add(block)
            queue.addAll(JournalStore.blocks(db,parent=block.id,ascending=true,limit=Int.MAX_VALUE))
        }
        val sources = blocks.associate { it.id to JournalStore.sourceIds(db,it.id).toSet() }
        val ids = sources.values.flatten().toMutableSet()
        db.rawQuery("SELECT id FROM ambient_memory WHERE started_at BETWEEN ? AND ? AND low_info=0",
            arrayOf(ranges.minOf { it.from }.toString(),ranges.maxOf { it.through }.toString())).use { c ->
            while (c.moveToNext()) ids.add(c.getString(0))
        }
        val all = ids.map { checkNotNull(MemoryStore.read(db,it)) }
        val owned = sources.values.flatten().toHashSet()
        val sessions = all.filter { it.id in owned }.mapTo(hashSetOf()) { it.sessionId }
        val rows = all.filter { it.sessionId in sessions }
            .sortedWith(compareBy({ it.startedAt },{ it.id }))
        val excluded = mutableMapOf<String,MutableSet<String>>()
        for (batch in blocks.map { it.id }.chunked(500)) {
            db.rawQuery("""SELECT block_id,page_id FROM block_page WHERE origin='excluded'
                AND block_id IN (${batch.joinToString(",") { "?" }})""",batch.toTypedArray()).use { c ->
                while (c.moveToNext()) excluded.getOrPut(c.getString(0)) { mutableSetOf() }.add(c.getString(1))
            }
        }
        val blockIds = blocks.map { it.id }
        return ReviewSnapshot(ranges,blocks,sources,rows,excluded,db.editedText(blockIds),
            JournalCategories.list(db),JournalCategories.links(db,blockIds))
    }

    suspend fun commit(context: Context, snapshot: ReviewSnapshot, events: List<ReviewedEvent>,
        expected: EntityCatalog? = null) {
        SessionStore.locked(context) { db -> db.inTransaction {
            for (range in snapshot.ranges) {
                check(rawQuery("SELECT first_at,last_at,from_at,through_at FROM event_review WHERE root_id=?",
                    arrayOf(range.id)).use { c -> c.moveToFirst() &&
                    range == ReviewRange(range.id,c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3)) })
            }
            check(EventReviewStore.snapshot(this,snapshot.ranges) == snapshot)
            val roots = events.flatMap { it.roots }
            check(roots.size == snapshot.ranges.size && roots.toSet() == snapshot.ranges.map { it.id }.toSet())
            val entities = EntityBatch(context,this,snapshot.rows,expected,
                events.flatMap { it.entities + it.topics.flatMap { t -> t.entities } },
                events.flatMap { it.people + it.topics.flatMap { t -> t.people } })
            for (event in events) rewrite(snapshot,event,entities)
            for (id in roots) delete("event_review","root_id=?",arrayOf(id))
        } }
        JournalStore.changes.update { it + 1 }
        JournalVectors.changes.update { it + 1 }
    }

    private fun SQLiteDatabase.rewrite(snapshot: ReviewSnapshot, event: ReviewedEvent, entities: EntityBatch) {
        val members = event.roots.toMutableSet()
        for (b in snapshot.blocks) if (b.parent in members) members.add(b.id)
        val blocks = snapshot.blocks.filter { it.id in members }
        val sources = snapshot.sources
        val root = blocks.filter { it.id in event.roots }.minWith(compareBy({ it.id !in snapshot.edits }, { it.at }))
        val notes = blocks.filter { it.kind == "note" && it.id != root.id && sources.getValue(it.id).isNotEmpty() }.toMutableList()
        val allSources = blocks.flatMap { sources.getValue(it.id) }.toSet()
        check(allSources.isNotEmpty())
        val decisions = event.entities + event.topics.flatMap { it.entities }
        check(event.topics.all { it.sources.isNotEmpty() && allSources.containsAll(it.sources) &&
            it.entities.all { d -> it.sources.containsAll(d.sources) } })
        val candidates = blocks.flatMapTo(mutableSetOf()) { it.pages } +
            decisions.mapNotNull { it.pageId.ifEmpty { null } }
        val sharedSources = event.topics.flatMap { it.sources }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        fun save(old: JournalBlock?, title: String, body: String, ids: Set<String>, parent: String?,
            people: Set<String>, choices: List<EntityDecision>, categories: Set<String>): String {
            val edited = old?.let { snapshot.edits[it.id] }
            val finalTitle = if (old != null && edited?.title == true) old.title else title
            val finalBody = if (old != null && edited?.body == true) old.body else body
            val evidenceIds = if (old != null && edited != null) ids + sources.getValue(old.id) else ids
            val at = snapshot.rows.first { it.id in evidenceIds }.startedAt
            if (old != null) delete("block_source","block_id=?",arrayOf(old.id))
            val inherited = blocks.filter { b ->
                val evidence = sources.getValue(b.id)
                evidence.isNotEmpty() && evidence.all { it in ids } &&
                    (parent == null || b.id == old?.id ||
                        (b.id != root.id || evidence != allSources) && evidence.any { it !in sharedSources })
            }.flatMapTo(mutableSetOf()) { it.pages }
            if (parent != null) inherited.addAll(entities.matching(ids,finalTitle,finalBody,candidates))
            // Sibling topics may cite exactly the same speech. Only merged roots share exclusions.
            val excluded = if (parent == null) event.roots.flatMapTo(hashSetOf()) { snapshot.excluded[it].orEmpty() }
                else emptySet()
            val pages = entities.resolve(ids,people,choices,inherited,old?.id,excluded)
            if (old != null) {
                delete("block_page","block_id=? AND origin='agent'",arrayOf(old.id))
                delete("block_category","block_id=? AND origin='agent'",arrayOf(old.id))
            }
            val id = JournalStore.put(this,old,at,EntryDraft(finalTitle,finalBody,pages=pages,sources=evidenceIds,
                categories=categories),parent,true)
            execSQL("UPDATE block SET parent_id=?,occurred_at=? WHERE id=?",arrayOf<Any?>(parent,at,id))
            return id
        }
        val mentioned = event.people + event.topics.flatMap { it.people }
        save(root,event.title,event.body,allSources,null,mentioned,decisions,event.categories)
        // Reserve exact matches first so a reordered topic cannot take a sibling's identity.
        val matches = event.topics.map { topic ->
            notes.firstOrNull { it.title == topic.title && sources.getValue(it.id).any(topic.sources::contains) }
                ?.also { notes.remove(it) }
        }
        val topics = event.topics.mapIndexed { index, topic ->
            val old = matches[index] ?: run {
                val terms = ContentIndex.terms(topic.title)
                notes.filter { sources.getValue(it.id).any(topic.sources::contains) }
                    .maxWithOrNull(compareBy({ sources.getValue(it.id).count(topic.sources::contains) },
                        { ContentIndex.terms(it.title).count(terms::contains) }))?.also { notes.remove(it) }
            }
            val people = topic.people + groundedEntities(mentioned,listOf(topic.title,topic.body))
            val own = topic.entities.mapTo(hashSetOf()) { entityKey(it.mention) }
            val supported = event.entities.mapNotNull { d ->
                val shared = d.sources.intersect(topic.sources)
                if (shared.isEmpty() || entityKey(d.mention) in own ||
                    groundedEntities(listOf(d.name,d.mention),listOf(topic.title,topic.body)).isEmpty()) null
                else d.copy(sources=shared,addAlias=false)
            }
            val id = save(old,topic.title,topic.body,topic.sources,root.id,people,topic.entities + supported,topic.categories)
            topic to id
        }
        for (old in notes) {
            if (old.id in snapshot.edits || old.parent != null && snapshot.categoryLinks[old.id]?.values?.any { it!="agent" } == true) {
                if (old.parent == null) execSQL("UPDATE block SET parent_id=? WHERE id=?",arrayOf(root.id,old.id))
                continue
            }
            val target = topics.maxByOrNull { it.first.sources.intersect(sources.getValue(old.id)).size }
                ?.takeIf { it.first.sources.any(sources.getValue(old.id)::contains) }?.second ?: root.id
            val mergeRoots = target == root.id && old.id in event.roots
            execSQL("""INSERT INTO block_page SELECT ?,page_id,origin FROM block_page WHERE block_id=? AND origin!='agent'
                AND (origin!='excluded' OR ?=1)
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin=excluded.origin
                WHERE block_page.origin='agent' AND excluded.origin IN ('confirmed','excluded')""",
                arrayOf<Any>(target,old.id,if (mergeRoots) 1 else 0))
            execSQL("UPDATE block SET parent_id=? WHERE parent_id=?",arrayOf(target,old.id))
            moveBlockReferences(old.id,target)
            moveCategories(old.id,if (old.id in event.roots) root.id else target,includeAutomatic=false)
            execSQL("UPDATE journal_chat SET links=replace(links,?,?) WHERE instr(links,?)>0",arrayOf(old.id,target,old.id))
            check(delete("block","id=?",arrayOf(old.id)) == 1)
        }
        execSQL("""INSERT OR IGNORE INTO journal_dirty SELECT ? WHERE NOT EXISTS
            (SELECT 1 FROM journal_summary WHERE day_start<=? AND day_end>?)""",arrayOf(root.at,root.at,root.at))
    }
}
