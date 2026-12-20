package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.journalInterval
import com.locusable.admh.domain.memory.MemorySegment
import java.time.Instant
import java.time.ZoneId

// Only new source commits advance evidence_revision. No backfill on upgrade.
internal fun SQLiteDatabase.createJournalReview() {
    execSQL("""CREATE TABLE IF NOT EXISTS journal_review(
        root_id TEXT PRIMARY KEY NOT NULL REFERENCES block(id) ON DELETE CASCADE,
        session_id TEXT NOT NULL, last_at INTEGER NOT NULL, auto_revision INTEGER NOT NULL,
        evidence_revision INTEGER NOT NULL, reviewed_revision INTEGER NOT NULL, needs_review INTEGER NOT NULL)""")
    execSQL("CREATE INDEX IF NOT EXISTS review_due ON journal_review(needs_review,last_at)")
    execSQL("CREATE INDEX IF NOT EXISTS review_session ON journal_review(session_id,last_at)")
}

internal fun SQLiteDatabase.invalidateCurrentSummary(at: Long) {
    val zone = ZoneId.systemDefault()
    val day = MemoryDay(Instant.ofEpochMilli(at).atZone(zone).toLocalDate(),zone)
    if (at >= day.summaryTime.toInstant().toEpochMilli()) return
    if (delete("journal_summary","day_start=? AND day_start NOT IN (SELECT day_start FROM journal_snapshot)",
            arrayOf(day.start.toString())) > 0) {
        execSQL("INSERT OR IGNORE INTO journal_dirty VALUES(?)",arrayOf(day.start))
        JournalWork.success(this,"day/${day.start}")
    }
}

private const val GAP = 5 * 60_000L

// A manual change to a child also protects its parent, whose sources include that child.
internal fun SQLiteDatabase.protectReview(root: String?) {
    if (root != null) execSQL("UPDATE journal_review SET auto_revision=-1,needs_review=0 WHERE root_id=?",arrayOf(root))
}

internal fun SQLiteDatabase.recordReviewEvidence(ids: List<String>, drafts: List<EntryDraft>,
    sources: Map<String,MemorySegment>) {
    val roots = drafts.indices.filter { drafts[it].kind == "note" }.groupBy { i ->
        val d = drafts[i]
        d.existingRoot?.id ?: d.mergeInto?.parent ?: ids[d.parentIndex.takeIf { it >= 0 } ?: i]
    }
    for ((id, indices) in roots) {
        val rows = indices.flatMap { drafts[it].sources }.map(sources::getValue)
        val last = rows.maxByOrNull { it.endedAt } ?: continue
        val protected = indices.flatMap { drafts[it].priorTopics }.any { prior ->
            rawQuery("SELECT auto_revision FROM journal_review WHERE root_id=?",arrayOf(prior.id)).use {
                if (it.moveToFirst()) it.getInt(0) != prior.revision else prior.revision != 0
            }
        }
        val old = indices.firstNotNullOfOrNull { drafts[it].mergeInto?.takeIf { b -> b.id == id } }
        // If someone edited this note, preserve their version even after future additions.
        val before = old?.revision ?: JournalStore.blocks(this,id=id).single().revision
        execSQL("""INSERT INTO journal_review
            SELECT id,?,?,revision,1,0,1 FROM block WHERE id=? AND parent_id IS NULL AND
            (?=0 OR EXISTS (SELECT 1 FROM journal_review WHERE root_id=? AND auto_revision=?))
            ON CONFLICT(root_id) DO UPDATE SET session_id=excluded.session_id,last_at=excluded.last_at,
                auto_revision=excluded.auto_revision,evidence_revision=evidence_revision+1,
                needs_review=1
            WHERE auto_revision=?""",arrayOf<Any>(last.sessionId,last.startedAt,
                id,before,id,before,before))
        if (protected) protectReview(id)
    }
}

internal data class ReviewRoot(val id: String, val version: Long, val at: Long)
internal data class ReviewSnapshot(
    val ranges: List<ReviewRoot>, val blocks: List<JournalBlock>,
    val sources: Map<String,Set<String>>, val rows: List<MemorySegment>,
    val context: List<MemorySegment>, val excluded: Map<String,Set<String>>, val categories: List<JournalCategory>,
    val categoryLinks: Map<String,Map<String,String>>,
)
internal data class ReviewedTopic(val title: String, val body: String, val sources: Set<String>,
    val people: Set<String> = emptySet(), val entities: List<EntityDecision> = emptyList(),
    val categories: Set<String> = emptySet())
internal data class ReviewedEvent(val roots: List<String>, val title: String, val body: String,
    val topics: List<ReviewedTopic>, val people: Set<String> = emptySet(), val entities: List<EntityDecision> = emptyList(),
    val categories: Set<String> = emptySet())

internal object JournalReview {
    private const val due = """FROM journal_review r JOIN block b ON b.id=r.root_id
        WHERE r.needs_review=1 AND r.reviewed_revision<r.evidence_revision
        AND b.parent_id IS NULL AND b.revision=r.auto_revision"""

    fun pendingBefore(db: SQLiteDatabase, boundary: Long) =
        db.rawQuery("SELECT 1 $due AND r.last_at<? LIMIT 1",arrayOf(boundary.toString())).use { it.moveToFirst() }

    // A continuous prefix of new evidence, never a scan of past days.
    fun next(db: SQLiteDatabase, cutoff: Long): ReviewSnapshot? {
        // Reduce only the next ordered prefix after an invalid or oversized response.
        val failures = db.rawQuery("SELECT failures FROM journal_backoff WHERE job=?",
            arrayOf(JournalWork.REVIEW)).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        val limit = 12 shr failures.coerceIn(0,3)
        val ranges = db.rawQuery("""SELECT r.root_id,r.evidence_revision,r.last_at $due
            ORDER BY r.last_at,b.occurred_at,r.root_id LIMIT ?""",arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(ReviewRoot(c.getString(0),c.getLong(1),c.getLong(2)))
            }
        }
        val first = ranges.firstOrNull()?.at ?: return null
        val end = minOf(first+GAP+1,journalInterval(first).second)
        if (cutoff < first+GAP || db.rawQuery("SELECT 1 FROM journal_pending WHERE started_at<? LIMIT 1",
                arrayOf(end.toString())).use { it.moveToFirst() }) return null
        val batch = ranges.takeWhile { it.at < end }
        if (cutoff < batch.last().at + GAP) return null
        return snapshot(db,batch,cutoff).takeIf { s -> s.rows.all { it.endedAt <= cutoff-GAP } }
    }

    private fun snapshot(db: SQLiteDatabase, ranges: List<ReviewRoot>, cutoff: Long): ReviewSnapshot {
        val blocks = mutableListOf<JournalBlock>()
        val queue = ArrayDeque(ranges.map { JournalStore.blocks(db,id=it.id).single() })
        while (queue.isNotEmpty()) {
            val block = queue.removeFirst()
            blocks.add(block)
            queue.addAll(JournalStore.blocks(db,parent=block.id,ascending=true,limit=Int.MAX_VALUE))
        }
        val sources = blocks.associate { it.id to JournalStore.sourceIds(db,it.id).toSet() }
        val rows = sources.values.flatten().distinct().map { checkNotNull(MemoryStore.read(db,it)) }
            .sortedWith(compareBy({ it.startedAt },{ it.id }))
        val excluded = mutableMapOf<String,MutableSet<String>>()
        for (batch in blocks.map { it.id }.chunked(500)) {
            db.rawQuery("""SELECT block_id,page_id FROM block_page WHERE origin='excluded'
                AND block_id IN (${batch.joinToString(",") { "?" }})""",batch.toTypedArray()).use { c ->
                while (c.moveToNext()) excluded.getOrPut(c.getString(0)) { mutableSetOf() }.add(c.getString(1))
            }
        }
        val blockIds = blocks.map { it.id }
        return ReviewSnapshot(ranges,blocks,sources,rows,MemoryStore.replies(db,rows,cutoff,review=true),excluded,
            JournalCategories.list(db),JournalCategories.links(db,blockIds))
    }

    suspend fun commit(context: Context, snapshot: ReviewSnapshot, events: List<ReviewedEvent>,
        expected: EntityCatalog, cutoff: Long) = JournalStore.write(context,index=events.isNotEmpty()) {
        if (next(this,cutoff) != snapshot) return@write false
        if (events.isNotEmpty()) {
            val roots = events.flatMap { it.roots }
            check(roots.size == snapshot.ranges.size && roots.toSet() == snapshot.ranges.map { it.id }.toSet())
            val entities = EntityBatch(context,this,snapshot.rows,expected,
                events.flatMap { it.entities + it.topics.flatMap { t -> t.entities } },
                events.flatMap { it.people + it.topics.flatMap { t -> t.people } })
            for (event in events) rewrite(snapshot,event,entities)
            invalidateCurrentSummary(snapshot.blocks.minOf { it.at })
        }
        for (range in snapshot.ranges) {
            execSQL("""UPDATE journal_review SET reviewed_revision=evidence_revision,needs_review=0,
                auto_revision=(SELECT revision FROM block WHERE id=root_id)
                WHERE root_id=? AND evidence_revision=?""",arrayOf<Any>(range.id,range.version))
        }
        JournalWork.success(this,JournalWork.REVIEW)
        true
    }

    private fun SQLiteDatabase.rewrite(snapshot: ReviewSnapshot, event: ReviewedEvent, entities: EntityBatch) {
        val members = event.roots.toMutableSet()
        for (b in snapshot.blocks) if (b.parent in members) members.add(b.id)
        val blocks = snapshot.blocks.filter { it.id in members }
        val sources = snapshot.sources
        val root = blocks.filter { it.id in event.roots }.minBy { it.at }
        // Tasks retain their identity and completion state even when their parent disappears.
        for (task in blocks.filter { it.kind == "todo" && it.parent != root.id })
            execSQL("UPDATE block SET parent_id=? WHERE id=?",arrayOf(root.id,task.id))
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
            val at = snapshot.rows.first { it.id in ids }.startedAt
            if (old != null) delete("block_source","block_id=?",arrayOf(old.id))
            val inherited = blocks.filter { b ->
                val evidence = sources.getValue(b.id)
                evidence.isNotEmpty() && evidence.all { it in ids } &&
                    (parent == null || b.id == old?.id ||
                        (b.id != root.id || evidence != allSources) && evidence.any { it !in sharedSources })
            }.flatMapTo(mutableSetOf()) { it.pages }
            if (parent != null) inherited.addAll(entities.matching(ids,title,body,candidates))
            // Sibling topics may cite exactly the same speech. Only merged roots share exclusions.
            val excluded = if (parent == null) event.roots.flatMapTo(hashSetOf()) { snapshot.excluded[it].orEmpty() }
                else emptySet()
            val pages = entities.resolve(ids,people,choices,inherited,old?.id,excluded)
            if (old != null) {
                delete("block_page","block_id=? AND origin='agent'",arrayOf(old.id))
                delete("block_category","block_id=? AND origin='agent'",arrayOf(old.id))
            }
            val id = JournalStore.put(this,old,at,EntryDraft(title,body,pages=pages,sources=ids,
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
            if (old.parent != null && snapshot.categoryLinks[old.id]?.values?.any { it!="agent" } == true) {
                execSQL("UPDATE block SET parent_id=? WHERE id=?",arrayOf(root.id,old.id))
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
    }
}
