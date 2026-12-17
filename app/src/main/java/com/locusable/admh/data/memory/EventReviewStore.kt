package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.JournalStore.linkMentions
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

internal data class ReviewRange(val id: String, val first: Long, val last: Long, val from: Long, val through: Long)
internal data class ReviewSnapshot(
    val ranges: List<ReviewRange>, val blocks: List<JournalBlock>,
    val sources: Map<String,Set<String>>, val rows: List<MemorySegment>
)
internal data class ReviewedTopic(val title: String, val body: String, val sources: Set<String>,
    val people: Set<String> = emptySet())
internal data class ReviewedEvent(val roots: List<String>, val title: String, val body: String,
    val topics: List<ReviewedTopic>, val people: Set<String> = emptySet())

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
        return ReviewSnapshot(ranges,blocks,sources,rows)
    }

    suspend fun commit(context: Context, snapshot: ReviewSnapshot, events: List<ReviewedEvent>) {
        SessionStore.locked(context) { db -> db.inTransaction {
            for (range in snapshot.ranges) {
                check(rawQuery("SELECT first_at,last_at,from_at,through_at FROM event_review WHERE root_id=?",
                    arrayOf(range.id)).use { c -> c.moveToFirst() &&
                    range == ReviewRange(range.id,c.getLong(0),c.getLong(1),c.getLong(2),c.getLong(3)) })
            }
            check(EventReviewStore.snapshot(this,snapshot.ranges) == snapshot)
            val roots = events.flatMap { it.roots }
            check(roots.size == snapshot.ranges.size && roots.toSet() == snapshot.ranges.map { it.id }.toSet())
            for (event in events) rewrite(snapshot,event)
            for (id in roots) delete("event_review","root_id=?",arrayOf(id))
        } }
        JournalStore.changes.update { it + 1 }
        JournalVectors.changes.update { it + 1 }
    }

    private fun SQLiteDatabase.rewrite(snapshot: ReviewSnapshot, event: ReviewedEvent) {
        val members = event.roots.toMutableSet()
        for (b in snapshot.blocks) if (b.parent in members) members.add(b.id)
        val blocks = snapshot.blocks.filter { it.id in members }
        val sources = snapshot.sources
        val root = blocks.filter { it.id in event.roots }.minBy { it.at }
        val notes = blocks.filter { it.kind == "note" && it.id != root.id && sources.getValue(it.id).isNotEmpty() }.toMutableList()
        val allSources = blocks.flatMap { sources.getValue(it.id) }.toSet() + event.topics.flatMap { it.sources }
        check(allSources.isNotEmpty())
        fun save(old: JournalBlock?, title: String, body: String, ids: Set<String>, parent: String?, people: Set<String>): String {
            val at = snapshot.rows.first { it.id in ids }.startedAt
            if (old != null) delete("block_source","block_id=?",arrayOf(old.id))
            val pages = blocks.filter { b ->
                val evidence = sources.getValue(b.id)
                evidence.isNotEmpty() && evidence.all { it in ids }
            }.flatMapTo(mutableSetOf()) { it.pages }
            if (old != null && parent != null) {
                delete("block_page","block_id=? AND origin='agent'",arrayOf(old.id))
            }
            val id = JournalStore.put(this,old,at,EntryDraft(title,body,pages=pages,sources=ids),parent,true)
            linkMentions(id,people,snapshot.rows.filter { it.id in ids }.map { it.text })
            execSQL("UPDATE block SET parent_id=?,occurred_at=? WHERE id=?",arrayOf<Any?>(parent,at,id))
            return id
        }
        val mentioned = event.people + event.topics.flatMap { it.people }
        save(root,event.title,event.body,allSources,null,mentioned)
        val topics = event.topics.map { topic ->
            val old = notes.maxByOrNull { sources.getValue(it.id).intersect(topic.sources).size }
                ?.takeIf { sources.getValue(it.id).any(topic.sources::contains) }
            if (old != null) notes.remove(old)
            val people = topic.people + groundedEntities(mentioned,listOf(topic.title,topic.body))
            val id = save(old,topic.title,topic.body,topic.sources,root.id,people)
            topic to id
        }
        for (old in notes) {
            val target = topics.maxByOrNull { it.first.sources.intersect(sources.getValue(old.id)).size }
                ?.takeIf { it.first.sources.any(sources.getValue(old.id)::contains) }?.second ?: root.id
            execSQL("""INSERT INTO block_page SELECT ?,page_id,origin FROM block_page WHERE block_id=? AND origin!='agent'
                ON CONFLICT(block_id,page_id) DO UPDATE SET origin=excluded.origin
                WHERE block_page.origin='agent' AND excluded.origin IN ('confirmed','excluded')""",arrayOf(target,old.id))
            execSQL("UPDATE block SET parent_id=? WHERE parent_id=?",arrayOf(target,old.id))
            execSQL("INSERT OR IGNORE INTO block_reference SELECT ?,target FROM block_reference WHERE source=? AND target!=?",arrayOf(target,old.id,target))
            execSQL("INSERT OR IGNORE INTO block_reference SELECT source,? FROM block_reference WHERE target=? AND source!=?",arrayOf(target,old.id,target))
            execSQL("UPDATE journal_chat SET links=replace(links,?,?) WHERE instr(links,?)>0",arrayOf(old.id,target,old.id))
            check(delete("block","id=?",arrayOf(old.id)) == 1)
        }
        execSQL("""INSERT OR IGNORE INTO journal_dirty SELECT ? WHERE NOT EXISTS
            (SELECT 1 FROM journal_summary WHERE day_start<=? AND day_end>?)""",arrayOf(root.at,root.at,root.at))
    }
}
