package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase
import org.json.JSONArray

/** Facts retain the time of the supporting speech, independent of processing order. */
internal object JournalFacts {
    fun matches(db: SQLiteDatabase, blocks: List<JournalBlock>, term: String): Map<String,String> {
        return matchHistory(db,blocks,term).mapValues { it.value.second }
    }

    fun matchHistory(db: SQLiteDatabase, blocks: List<JournalBlock>, term: String): Map<String,Pair<Long,String>> {
        if (term.isBlank()) return emptyMap()
        val missing = blocks.filterNot { it.title.contains(term,true) || it.body.contains(term,true) }
        return buildMap {
            for (batch in missing.chunked(400)) {
                val keys = batch.map { it.id }
                db.rawQuery("""SELECT block_id,content,at FROM journal_fact
                    WHERE block_id IN (${keys.joinToString { "?" }}) AND instr(lower(content),lower(?))>0
                    ORDER BY block_id,at DESC,id DESC""", (keys + term).toTypedArray()).use { rows ->
                    while (rows.moveToNext()) putIfAbsent(rows.getString(0),rows.getLong(2) to rows.getString(1))
                }
            }
        }
    }

    fun history(db: SQLiteDatabase, id: String, limit: Int = Int.MAX_VALUE, offset: Int = 0): List<Pair<Long,String>> =
        db.rawQuery("""SELECT at,content FROM journal_fact WHERE block_id=?
            ORDER BY at,id LIMIT ? OFFSET ?""",arrayOf(id,limit.toString(),offset.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getLong(0) to rows.getString(1)) }
        }

    fun isEarlier(db: SQLiteDatabase, target: JournalBlock, at: Long): Boolean =
        db.rawQuery("""SELECT 1 FROM journal_fact WHERE block_id=? AND at>?
            UNION ALL SELECT 1 FROM block_source s JOIN ambient_memory m ON m.record_key=s.memory_id
            WHERE s.block_id=? AND m.started_at>? LIMIT 1""",
            arrayOf(target.id,at.toString(),target.id,at.toString())).use { it.moveToFirst() }

    fun preserve(db: SQLiteDatabase, block: JournalBlock) {
        if (history(db,block.id,limit=1).isNotEmpty()) return
        val ids = JournalStore.sourceIds(db,block.id)
        if (ids.isNotEmpty()) insert(db,block.id,block.at,block.body.ifBlank { block.title },"add",ids)
    }

    private fun insert(db: SQLiteDatabase, id: String, at: Long, text: String, action: String, sources: Collection<String>) {
        val last = db.rawQuery("""SELECT content FROM journal_fact WHERE block_id=? AND at<=?
            ORDER BY at DESC,id DESC LIMIT 1""",arrayOf(id,at.toString())).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
        if (last == text) return
        db.execSQL("""INSERT INTO journal_fact(block_id,at,content,action,evidence) VALUES(?,?,?,?,?)""",
            arrayOf<Any>(id,at,text,action,JSONArray(sources.sorted()).toString()))
    }

    fun record(db: SQLiteDatabase, id: String, draft: EntryDraft, at: Long) {
        val previous = draft.change.previous
        for (value in previous) insert(db,id,value.at,value.text,"add",listOf(value.source))
        val text = draft.body.ifBlank { draft.title }
        val target = draft.mergeInto
        if (previous.isEmpty() && target != null && (text == target.body ||
                (!draft.change.replace && text in target.body.lines()))) return
        val action = when {
            draft.change.replace || previous.isNotEmpty() -> "replace"
            draft.mergeInto != null -> "append"
            else -> "add"
        }
        val current = draft.sources - previous.filter { it.at < at }.map { it.source }.toSet()
        insert(db,id,at,text,action,current)
    }

    /** Reassign before deleting a merged root. A fact is indivisible, even with several citations. */
    fun redistribute(db: SQLiteDatabase, targets: Map<String,List<Int>>, groups: List<EventGroup>, ids: List<String>) {
        val destinations = groups.map { it.sources.toSet() }
        val moves = mutableMapOf<Long,String>()
        for ((root, indices) in targets) {
            db.rawQuery("SELECT id,evidence FROM journal_fact WHERE block_id=?",arrayOf(root)).use { rows ->
                while (rows.moveToNext()) {
                    val evidence = JSONArray(rows.getString(1))
                    val best = indices.maxBy { i ->
                        (0 until evidence.length()).count { evidence.getString(it) in destinations[i] }
                    }
                    if (ids[best] != root) moves[rows.getLong(0)] = ids[best]
                }
            }
        }
        for ((fact, target) in moves) {
            db.execSQL("UPDATE journal_fact SET block_id=? WHERE id=?",arrayOf<Any>(target,fact))
        }
    }
}
