package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.ContentIndex
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import kotlinx.coroutines.flow.update
import kotlin.math.abs

internal fun SQLiteDatabase.createBlockLinking() {
    execSQL("ALTER TABLE block_reference ADD COLUMN automatic INTEGER NOT NULL DEFAULT 0")
    execSQL("""CREATE TABLE block_link_pending(block_id TEXT PRIMARY KEY NOT NULL
        REFERENCES block(id) ON DELETE CASCADE, historical INTEGER NOT NULL DEFAULT 0)""")
    execSQL("INSERT INTO block_link_pending SELECT id,1 FROM block ORDER BY occurred_at,id")
    createBlockLinkTriggers()
}

internal fun SQLiteDatabase.createBlockLinkTriggers() {
    val fields = "title,body,kind,done,parent_id,occurred_at"
    val changed = fields.split(',').joinToString(" OR ") { "OLD.$it IS NOT NEW.$it" }
    for ((name, event, id) in listOf(
        Triple("new", "AFTER INSERT ON block", "NEW.id"),
        Triple("edit", "AFTER UPDATE OF $fields ON block WHEN $changed", "NEW.id"),
        Triple("page_add", "AFTER INSERT ON block_page", "NEW.block_id"),
        Triple("page_edit", "AFTER UPDATE OF origin ON block_page WHEN OLD.origin!=NEW.origin", "NEW.block_id"),
        Triple("page_remove", "AFTER DELETE ON block_page", "OLD.block_id"),
    )) {
        execSQL("""CREATE TRIGGER block_link_$name $event BEGIN
            INSERT INTO block_link_pending(block_id) SELECT id FROM block WHERE id=$id
            ON CONFLICT(block_id) DO UPDATE SET historical=0 WHERE historical=1;
        END""")
    }
    execSQL("""CREATE TRIGGER block_link_delete BEFORE DELETE ON block BEGIN
        INSERT INTO block_link_pending(block_id) SELECT source FROM block_reference WHERE target=OLD.id AND automatic=1
        ON CONFLICT(block_id) DO NOTHING;
    END""")
}

internal fun SQLiteDatabase.moveBlockReferences(old: String, keep: String) {
    for ((from, to) in listOf("source" to "target", "target" to "source")) {
        execSQL("""INSERT INTO block_reference($from,$to,automatic)
            SELECT ?,$to,automatic FROM block_reference WHERE $from=? AND $to!=?
            ON CONFLICT(source,target) DO UPDATE SET automatic=min(automatic,excluded.automatic)""",
            arrayOf(keep,old,keep))
    }
    // The merged entry may temporarily inherit two full sets before its next background review.
    execSQL("""DELETE FROM block_reference WHERE source=? AND automatic=1 AND target IN (
        SELECT r.target FROM block_reference r JOIN block b ON b.id=r.target
        WHERE r.source=? AND r.target!=? AND r.automatic=1
        ORDER BY b.occurred_at DESC,b.id DESC LIMIT -1 OFFSET $MAX_AUTO_LINKS
    )""",arrayOf(keep,keep,old))
    execSQL("""INSERT INTO block_link_pending(block_id) VALUES(?)
        ON CONFLICT(block_id) DO UPDATE SET historical=0""",arrayOf(keep))
}

internal data class BlockLink(val source: String, val target: String)
internal const val MAX_AUTO_LINKS = 3
internal data class BlockLinkBatch(
    val pending: List<String>, val blocks: Map<String,JournalBlock>,
    val candidates: Set<BlockLink>, val previous: Set<BlockLink>, val fixed: Set<BlockLink>,
    val historical: Set<String>, val reserved: Set<BlockLink>,
) {
    val sources: Set<String> = candidates.mapTo(mutableSetOf()) { it.source }
}

internal object BlockLinks {
    private fun reviewing(db: SQLiteDatabase) = db.rawQuery("""WITH RECURSIVE drafts(id) AS (
        SELECT root_id FROM event_review UNION SELECT b.id FROM block b JOIN drafts d ON b.parent_id=d.id
        ) SELECT id FROM drafts""",null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }

    private fun existing(db: SQLiteDatabase, ids: List<String>, automatic: Boolean,
        drafts: Set<String> = emptySet(), historical: Set<String> = emptySet()): Set<BlockLink> {
        val marks = ids.joinToString(",") { "?" }
        return db.rawQuery("""SELECT source,target FROM block_reference
            WHERE automatic=${if (automatic) 1 else 0} AND (source IN ($marks) OR target IN ($marks))
            ORDER BY source,target""",(ids + ids).toTypedArray()).use { c ->
            buildSet {
                while (c.moveToNext()) {
                    val source = c.getString(0)
                    val target = c.getString(1)
                    if (source in drafts || target in drafts || (source !in ids && target in historical)) continue
                    add(BlockLink(source,target))
                }
            }
        }
    }

    private fun outgoing(db: SQLiteDatabase, sources: Set<String>): Set<BlockLink> = buildSet {
        for (batch in sources.chunked(500)) {
            db.rawQuery("""SELECT source,target FROM block_reference WHERE automatic=1
                AND source IN (${batch.joinToString(",") { "?" }}) ORDER BY source,target""",batch.toTypedArray()).use { c ->
                while (c.moveToNext()) add(BlockLink(c.getString(0),c.getString(1)))
            }
        }
    }

    fun next(db: SQLiteDatabase, limit: Int = 10): BlockLinkBatch? {
        val drafts = reviewing(db)
        val historical = hashSetOf<String>()
        val pending = db.rawQuery("SELECT block_id,historical FROM block_link_pending ORDER BY rowid DESC",null).use { c ->
            buildList {
                while (size < limit && c.moveToNext()) {
                    val id = c.getString(0)
                    if (id in drafts) continue
                    add(id)
                    if (c.getInt(1) == 1) historical.add(id)
                }
            }
        }
        if (pending.isEmpty()) return null
        val touched = existing(db,pending,true,drafts,historical)
        val fixed = existing(db,pending,false)
        val cache = mutableMapOf<String,JournalBlock>()
        fun block(id: String) = cache.getOrPut(id) { JournalStore.blocks(db,id=id).single() }
        fun root(b: JournalBlock): String {
            var current = b
            while (true) current = block(current.parent ?: return current.id)
        }
        val wordCache = mutableMapOf<String,Set<String>>()
        fun terms(b: JournalBlock) = wordCache.getOrPut(b.id) {
            ContentIndex.terms(b.title + " " + b.body.takeLast(320)).filterTo(hashSetOf()) { it.length > 1 }
        }
        val links = linkedSetOf<BlockLink>()
        fun candidate(a: JournalBlock, b: JournalBlock): BlockLink? {
            if (a.id == b.id || b.id in drafts || root(a) == root(b)) return null
            val link = if (compareValuesBy(a,b,{ it.at },{ it.id }) > 0) BlockLink(a.id,b.id) else BlockLink(b.id,a.id)
            return link.takeUnless { it in fixed || BlockLink(it.target,it.source) in fixed }
        }
        // Always reconsider both ends of an existing edge, even if an edit removed all shared terms.
        for (link in touched) candidate(block(link.source),block(link.target))?.let(links::add)
        for (id in pending) {
            val entry = block(id)
            // On upgrade each pair belongs to its newer entry. Edits can affect either end.
            val nearby = buildList {
                addAll(JournalStore.blocks(db,end=entry.at+1,limit=64))
                if (id !in historical) addAll(JournalStore.blocks(db,start=entry.at,ascending=true,limit=64))
                for (page in entry.pages.sorted().take(8)) {
                    addAll(JournalStore.blocks(db,end=entry.at+1,page=page,limit=16))
                    if (id !in historical) addAll(JournalStore.blocks(db,start=entry.at,page=page,ascending=true,limit=16))
                }
            }.distinctBy { it.id }
            for (b in nearby) cache[b.id] = b
            val words = terms(entry)
            nearby.mapNotNull { b ->
                val link = candidate(entry,b) ?: return@mapNotNull null
                if (id in historical && link.source != id) return@mapNotNull null
                val score = b.pages.count(entry.pages::contains) * 3 + terms(b).count(words::contains)
                if (score == 0) null else Triple(link,score,abs(entry.at-b.at))
            }.sortedWith(compareByDescending<Triple<BlockLink,Int,Long>> { it.second }.thenBy { it.third })
                .take(6).mapTo(links) { it.first }
        }
        // An older target can be the only pending block. Rank its newer source's existing links together.
        val sources = links.mapTo(mutableSetOf()) { it.source }
        val previous = touched + outgoing(db,sources)
        for (link in previous - touched) {
            if (link.target !in drafts && root(block(link.source)) != root(block(link.target))) links.add(link)
        }
        val reserved = previous.filterTo(mutableSetOf()) { it.target in drafts }
        val ids = (pending + (links + previous - reserved).flatMap { listOf(it.source,it.target) }).distinct()
        return BlockLinkBatch(pending,ids.associateWith(::block),links,previous,fixed,historical,reserved)
    }

    suspend fun commit(context: Context, batch: BlockLinkBatch, selected: Set<BlockLink>) {
        require(batch.candidates.containsAll(selected))
        require(selected.groupingBy { it.source }.eachCount().values.all { it <= MAX_AUTO_LINKS })
        val changed = SessionStore.locked(context) { db -> db.inTransaction {
            val drafts = reviewing(this)
            if (batch.blocks.any { (id,b) -> id in drafts || JournalStore.blocks(this,id=id).singleOrNull() != b })
                return@inTransaction false
            val current = existing(this,batch.pending,true,drafts,batch.historical) + outgoing(this,batch.sources)
            if (current != batch.previous || existing(this,batch.pending,false) != batch.fixed) return@inTransaction false
            // Draft links stay in place until their review completes and still occupy a slot.
            if (batch.reserved.any { it.target !in drafts }) return@inTransaction false
            val kept = batch.reserved.toMutableSet()
            val reserved = kept.groupingBy { it.source }.eachCount()
            for ((source,links) in selected.groupBy { it.source }) {
                kept.addAll(links.take((MAX_AUTO_LINKS - reserved.getOrDefault(source,0)).coerceAtLeast(0)))
            }
            for (link in current - kept) {
                delete("block_reference","source=? AND target=? AND automatic=1",arrayOf(link.source,link.target))
            }
            for (link in kept - current) {
                execSQL("INSERT OR IGNORE INTO block_reference(source,target,automatic) VALUES(?,?,1)",
                    arrayOf(link.source,link.target))
            }
            for (id in batch.pending) delete("block_link_pending","block_id=?",arrayOf(id))
            current != kept
        } }
        if (changed) JournalStore.changes.update { it + 1 }
    }
}
