package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.memory.JournalStore.inheritPages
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

internal fun SQLiteDatabase.recordReviewEvidence(ids: List<String>, drafts: List<EntryDraft>,
    sources: Map<String,MemorySegment>, requested: Boolean?) {
    val roots = drafts.indices.filter { drafts[it].kind == "note" }.groupBy { i ->
        val d = drafts[i]
        d.existingRoot?.id ?: d.mergeInto?.parent ?: ids[d.parentIndex.takeIf { it >= 0 } ?: i]
    }
    val fallback = mutableMapOf<String,Long>()
    for ((id, indices) in roots) {
        val rows = indices.flatMap { drafts[it].sources }.map(sources::getValue)
        val last = rows.maxByOrNull { it.endedAt } ?: continue
        val old = indices.firstNotNullOfOrNull { drafts[it].mergeInto?.takeIf { b -> b.id == id } }
        // If someone edited this note, preserve their version even after future additions.
        val before = old?.revision ?: JournalStore.blocks(this,id=id).single().revision
        execSQL("""INSERT INTO journal_review
            SELECT id,?,?,revision,1,0,? FROM block WHERE id=? AND parent_id IS NULL AND
            (?=0 OR EXISTS (SELECT 1 FROM journal_review WHERE root_id=? AND auto_revision=?))
            ON CONFLICT(root_id) DO UPDATE SET session_id=excluded.session_id,last_at=excluded.last_at,
                auto_revision=excluded.auto_revision,evidence_revision=evidence_revision+1,
                needs_review=max(needs_review,excluded.needs_review)
            WHERE auto_revision=?""",arrayOf<Any>(last.sessionId,last.startedAt,if(requested==true) 1 else 0,
                id,before,id,before,before))
        if (requested == null) fallback[id] = journalInterval(last.startedAt).first
        if (requested == false) {
            execSQL("UPDATE journal_review SET reviewed_revision=evidence_revision WHERE root_id=? AND needs_review=0",arrayOf(id))
        }
    }
    // Compatibility with providers omitting the optional flag. Only independent
    // unreviewed notes in the same conversation can form a fallback group.
    for ((id,start) in fallback) {
        execSQL("""UPDATE journal_review AS r SET needs_review=1 WHERE r.root_id=? AND
            r.evidence_revision>r.reviewed_revision AND (
            SELECT count(*) FROM journal_review p JOIN block b ON b.id=p.root_id
            WHERE p.session_id=r.session_id AND p.last_at BETWEEN max(?,r.last_at-?) AND r.last_at
            AND b.parent_id IS NULL AND b.revision=p.auto_revision
            AND p.reviewed_revision<p.evidence_revision
            AND NOT EXISTS (SELECT 1 FROM block WHERE parent_id=b.id))>=3""",arrayOf<Any>(id,start,GAP))
    }
}

internal data class ReviewNote(val block: JournalBlock, val version: Long, val children: List<JournalBlock>,
    val sources: List<MemorySegment>)
internal data class ReviewChange(val members: List<Int>, val title: String, val body: String)

internal object JournalReview {
    fun next(db: SQLiteDatabase, cutoff: Long): List<ReviewNote> {
        val (id,session,at) = db.rawQuery("""SELECT r.root_id,r.session_id,r.last_at
            FROM journal_review r JOIN block b ON b.id=r.root_id
            WHERE r.needs_review=1 AND r.reviewed_revision<r.evidence_revision
            AND b.parent_id IS NULL AND b.revision=r.auto_revision ORDER BY r.last_at,r.root_id LIMIT 1""",null).use {
            if (!it.moveToFirst()) return emptyList()
            Triple(it.getString(0),it.getString(1),it.getLong(2))
        }
        val (from,until) = journalInterval(at)
        val start = maxOf(at-GAP,from)
        val end = minOf(at+GAP+1,until)
        // The same worker drains the ready prefix first. Never race a newer batch.
        if (cutoff < at + 30_000 || db.rawQuery("SELECT 1 FROM journal_pending WHERE started_at<? LIMIT 1",
                arrayOf(end.toString())).use { it.moveToFirst() }) return emptyList()
        val notes = db.rawQuery("""SELECT r.root_id,r.evidence_revision FROM journal_review r
            JOIN block b ON b.id=r.root_id WHERE r.session_id=? AND r.last_at>=? AND r.last_at<?
            AND r.reviewed_revision<r.evidence_revision AND b.parent_id IS NULL AND b.revision=r.auto_revision
            ORDER BY (r.root_id=?) DESC,r.needs_review DESC,r.last_at,r.root_id LIMIT 16""",
            arrayOf(session,start.toString(),end.toString(),id)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val root = JournalStore.blocks(db,id=cursor.getString(0)).single()
                    val children = JournalStore.blocks(db,parent=root.id,ascending=true,limit=Int.MAX_VALUE)
                    val evidence = (listOf(root)+children).flatMap { JournalStore.sources(db,it.id) }
                        .distinctBy { it.id }.sortedBy { it.startedAt }
                    add(ReviewNote(root,cursor.getLong(1),children,evidence))
                }
            }
        }
        if (notes.any { n -> n.sources.any { it.endedAt > cutoff - 30_000 } }) return emptyList()
        return notes.sortedBy { it.block.at }
    }

    suspend fun commit(context: Context, notes: List<ReviewNote>, changes: List<ReviewChange>, cutoff: Long) =
        JournalStore.write(context,index=changes.isNotEmpty()) {
            // Recheck evidence, user edits, membership and any arrivals during the call.
            if (next(this,cutoff) != notes) return@write false
            for (note in notes) {
                execSQL("UPDATE journal_review SET reviewed_revision=evidence_revision,needs_review=0 WHERE root_id=?",
                    arrayOf(note.block.id))
            }
            for (change in changes) {
                val members = change.members.map(notes::get)
                val first = members.minBy { it.block.at }
                if (members.size == 1) {
                    val b = first.block
                    if (b.title == change.title && b.body == change.body) continue
                    execSQL("UPDATE block SET title=?,body=?,revision=revision+1 WHERE id=?",
                        arrayOf(change.title,change.body,b.id))
                    execSQL("UPDATE journal_review SET auto_revision=auto_revision+1 WHERE root_id=?",arrayOf(b.id))
                } else {
                    val evidence = members.flatMap { it.sources }
                    val draft = EntryDraft(change.title,change.body,sources=evidence.mapTo(mutableSetOf()) { it.id })
                    val parent = JournalStore.put(this,null,first.block.at,draft,null,automatic=true)
                    for (item in members) execSQL("UPDATE block SET parent_id=?,revision=revision+1 WHERE id=?",
                        arrayOf(parent,item.block.id))
                    inheritPages(parent)
                    val last = evidence.maxBy { it.startedAt }
                    execSQL("INSERT INTO journal_review VALUES(?,?,?,0,1,1,0)",arrayOf<Any>(parent,last.sessionId,last.startedAt))
                }
                invalidateCurrentSummary(first.block.at)
            }
            JournalWork.success(this,JournalWork.REVIEW)
            true
        }
}
