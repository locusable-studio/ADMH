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
    execSQL("INSERT INTO block_link_pending(block_id,historical) SELECT id,1 FROM block ORDER BY occurred_at,id")
    createBlockLinkTriggers()
}

internal fun SQLiteDatabase.createBlockLinkTriggers(key: String = "id") {
    val fields = "title,body,kind,done,parent_id,occurred_at"
    val changed = fields.split(',').joinToString(" OR ") { "OLD.$it IS NOT NEW.$it" }
    for ((name, event, id) in listOf(
        Triple("new", "AFTER INSERT ON block", "NEW.$key"),
        Triple("edit", "AFTER UPDATE OF $fields ON block WHEN $changed", "NEW.$key"),
        Triple("page_add", "AFTER INSERT ON block_page", "NEW.block_id"),
        Triple("page_edit", "AFTER UPDATE OF origin ON block_page WHEN OLD.origin!=NEW.origin", "NEW.block_id"),
        Triple("page_remove", "AFTER DELETE ON block_page", "OLD.block_id"),
    )) {
        execSQL("""CREATE TRIGGER block_link_$name $event BEGIN
            INSERT INTO block_link_pending(block_id) SELECT $key FROM block WHERE $key=$id
            ON CONFLICT(block_id) DO UPDATE SET historical=0 WHERE historical=1;
        END""")
    }
    execSQL("""CREATE TRIGGER block_link_delete BEFORE DELETE ON block BEGIN
        INSERT INTO block_link_pending(block_id) SELECT source FROM block_reference WHERE target=OLD.$key AND automatic=1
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
    execSQL("""DELETE FROM block_reference WHERE source=? AND automatic=1 AND target IN (
        SELECT r.target FROM block_reference r JOIN block b ON b.record_key=r.target
        WHERE r.source=? AND r.target!=? AND r.automatic=1
        ORDER BY b.occurred_at DESC,b.record_key DESC LIMIT -1 OFFSET $MAX_AUTO_LINKS
    )""",arrayOf(keep,keep,old))
    execSQL("""INSERT INTO block_link_pending(block_id) VALUES(?)
        ON CONFLICT(block_id) DO UPDATE SET historical=0""",arrayOf(keep))
}

internal data class BlockLink(val source: String, val target: String)
internal const val MAX_AUTO_LINKS = 3
internal data class BlockLinkBatch(
    val pending: List<String>, val blocks: Map<String,JournalBlock>,
    val candidates: Set<BlockLink>, val previous: Set<BlockLink>, val fixed: Set<BlockLink>,
    val historical: Set<String>,
) {
    val sources: Set<String> = candidates.mapTo(mutableSetOf()) { it.source }
}

internal object BlockLinks {
    private fun existing(db: SQLiteDatabase, ids: List<String>, automatic: Boolean,
        historical: Set<String> = emptySet()): Set<BlockLink> {
        val marks = ids.joinToString(",") { "?" }
        return db.rawQuery("""SELECT source,target FROM block_reference
            WHERE automatic=${if (automatic) 1 else 0} AND (source IN ($marks) OR target IN ($marks))
            ORDER BY source,target""",(ids + ids).toTypedArray()).use { c ->
            buildSet {
                while (c.moveToNext()) {
                    val source = c.getString(0)
                    val target = c.getString(1)
                    if (source !in ids && target in historical) continue
                    add(BlockLink(source,target))
                }
            }
        }
    }

    internal fun outgoing(db: SQLiteDatabase, sources: Set<String>, automaticOnly: Boolean = true): Set<BlockLink> = buildSet {
        for (batch in sources.chunked(500)) {
            db.rawQuery("""SELECT source,target FROM block_reference WHERE ${if (automaticOnly) "automatic=1 AND" else ""}
                source IN (${batch.joinToString(",") { "?" }}) ORDER BY source,target""",batch.toTypedArray()).use { c ->
                while (c.moveToNext()) add(BlockLink(c.getString(0),c.getString(1)))
            }
        }
    }

    private fun readyPrefix(db: SQLiteDatabase, limit: Int, historical: MutableSet<String>): List<String> {
        val now = System.currentTimeMillis()
        return db.rawQuery("""SELECT p.block_id,p.historical,r.retry_at FROM block_link_pending p
            JOIN block b ON b.record_key=p.block_id LEFT JOIN journal_backoff r ON r.job='link/' || p.block_id
            ORDER BY b.occurred_at,p.block_id LIMIT ?""",arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    if (!c.isNull(2) && c.getLong(2)>now) break
                    val id = c.getString(0)
                    add(id)
                    if (c.getInt(1) == 1) historical.add(id)
                }
            }
        }
    }

    private fun direction(a: JournalBlock, b: JournalBlock, block: (String) -> JournalBlock): BlockLink? {
        fun root(row: JournalBlock): String {
            var current = row
            while (true) current = block(current.parent ?: return current.id)
        }
        if (a.id == b.id || root(a) == root(b)) return null
        return if (compareValuesBy(a,b,{ it.at },{ it.id }) > 0) BlockLink(a.id,b.id) else BlockLink(b.id,a.id)
    }

    fun record(db: SQLiteDatabase, id: String, targets: Set<String>) {
        fun block(key: String) = JournalStore.blocks(db,id=key).single()
        val entry = block(id)
        val links = targets.mapNotNull { direction(entry,block(it),::block) }
        for ((source,edges) in links.groupBy { it.source }) {
            val recent = edges.map { it.target }
            for (target in recent) {
                db.execSQL("""INSERT OR IGNORE INTO block_reference(source,target,automatic)
                    SELECT ?,?,1 WHERE NOT EXISTS(SELECT 1 FROM block_reference WHERE source=? AND target=?)""",
                    arrayOf(source,target,target,source))
            }
            val marks = recent.joinToString(",") { "?" }
            db.execSQL("""DELETE FROM block_reference WHERE source=? AND automatic=1 AND target IN (
                SELECT r.target FROM block_reference r JOIN block b ON b.record_key=r.target
                WHERE r.source=? AND r.automatic=1 ORDER BY (r.target IN ($marks)) DESC,
                    b.occurred_at DESC,b.record_key DESC LIMIT -1 OFFSET $MAX_AUTO_LINKS)""",
                (listOf(source,source) + recent).toTypedArray())
        }
    }

    fun next(db: SQLiteDatabase, limit: Int = 10, useVectors: Boolean = true): BlockLinkBatch? {
        val historical = hashSetOf<String>()
        val pending = readyPrefix(db,limit,historical)
        if (pending.isEmpty()) return null
        val touched = existing(db,pending,true,historical)
        val fixed = existing(db,pending,false)
        val cache = mutableMapOf<String,JournalBlock>()
        fun block(id: String) = cache.getOrPut(id) { JournalStore.blocks(db,id=id).single() }
        val vectors = if (useVectors) JournalRecall.indexedBlocks(db,pending) else emptyMap()
        val links = linkedSetOf<BlockLink>()
        fun candidate(a: JournalBlock, b: JournalBlock): BlockLink? {
            val link = direction(a,b,::block) ?: return null
            return link.takeUnless { it in fixed || BlockLink(it.target,it.source) in fixed }
        }
        // Preserve both ends for edits, including changes to the original target.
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
            val query = vectors[id]
            val indexed = if (query == null) emptyMap() else JournalRecall.indexedBlocks(db,nearby.map { it.id })
            val ranked = nearby.mapNotNull { b ->
                val link = candidate(entry,b) ?: return@mapNotNull null
                if (id in historical && link.source != id) return@mapNotNull null
                val vector = indexed[b.id]
                val score = if (query != null && vector != null) ContentIndex.cosine(query,vector) else 0.0
                Triple(link,score + b.pages.count(entry.pages::contains),abs(entry.at-b.at))
            }.sortedWith(compareByDescending<Triple<BlockLink,Double,Long>> { it.second }.thenBy { it.third })
            ranked.filter { it.second > 0 }.ifEmpty { ranked }.take(6).mapTo(links) { it.first }
        }
        // An older target can be the only pending block. Rank its newer source's existing links together.
        val sources = links.mapTo(mutableSetOf()) { it.source }
        val previous = touched + outgoing(db,sources)
        for (link in previous - touched) {
            if (direction(block(link.source),block(link.target),::block) != null) links.add(link)
        }
        val ids = (pending + (links + previous).flatMap { listOf(it.source,it.target) }).distinct()
        return BlockLinkBatch(pending,ids.associateWith(::block),links,previous,fixed,historical)
    }

    suspend fun commit(context: Context, batch: BlockLinkBatch, selected: Set<BlockLink>): Boolean {
        require(batch.candidates.containsAll(selected))
        require(selected.groupingBy { it.source }.eachCount().values.all { it <= MAX_AUTO_LINKS })
        val changed = SessionStore.locked(context) { db -> db.inTransaction {
            val historical = hashSetOf<String>()
            if (readyPrefix(this,batch.pending.size,historical) != batch.pending || historical != batch.historical)
                return@inTransaction null
            if (batch.blocks.any { (id,b) -> JournalStore.blocks(this,id=id).singleOrNull() != b })
                return@inTransaction null
            val current = existing(this,batch.pending,true,batch.historical) + outgoing(this,batch.sources)
            if (current != batch.previous || existing(this,batch.pending,false) != batch.fixed) return@inTransaction null
            for (link in current - selected) {
                delete("block_reference","source=? AND target=? AND automatic=1",arrayOf(link.source,link.target))
            }
            for (link in selected - current) {
                execSQL("INSERT OR IGNORE INTO block_reference(source,target,automatic) VALUES(?,?,1)",
                    arrayOf(link.source,link.target))
            }
            for (id in batch.pending) delete("block_link_pending","block_id=?",arrayOf(id))
            current != selected
        } } ?: return false
        if (changed) JournalStore.changes.update { it + 1 }
        return true
    }
}
