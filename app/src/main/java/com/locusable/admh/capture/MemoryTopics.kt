package com.locusable.admh.capture

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.data.inTransaction
import kotlinx.coroutines.flow.MutableStateFlow

internal const val TOPIC_GAP_MILLIS = 5 * 60_000L
internal const val TOPIC_BATCH_SIZE = 50
internal data class MemoryTopic(val id: String, val title: String, val summary: String, val startedAt: Long, val endedAt: Long, val revision: Int, val closed: Boolean = false)
internal data class MemoryTimelineEntry(val id: String, val startedAt: Long, val memory: MemorySegment? = null, val topic: MemoryTopic? = null, val hiddenByShortFilter: Boolean = false, val transcriptParts: List<MemorySegment> = emptyList())
internal data class TopicBatch(val memories: List<MemorySegment>, val previous: MemoryTopic?, val context: List<MemorySegment>)
internal data class TopicDraft(val sources: List<String>, val continues: Boolean, val standalone: Boolean = false)

internal fun SQLiteDatabase.createStandaloneMemories() {
    execSQL("CREATE TABLE memory_topic_standalone (memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE)")
}

internal fun SQLiteDatabase.createMemoryTopics() {
    execSQL("CREATE TABLE memory_topic (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, summary TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL, revision INTEGER NOT NULL, closed INTEGER NOT NULL DEFAULT 0)")
    execSQL("CREATE INDEX memory_topic_time ON memory_topic(started_at, id)")
    execSQL("CREATE TABLE memory_topic_source (memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE, topic_id TEXT NOT NULL REFERENCES memory_topic(id) ON DELETE CASCADE)")
    execSQL("CREATE INDEX memory_topic_source_topic ON memory_topic_source(topic_id, memory_id)")
}

internal object MemoryTopics {
    val changes = MutableStateFlow(0L)
    internal fun topic(db: SQLiteDatabase, id: String): MemoryTopic? = db.rawQuery(
        "SELECT id,title,summary,started_at,ended_at,revision,closed FROM memory_topic WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) MemoryTopic(it.getString(0),it.getString(1),it.getString(2),it.getLong(3),it.getLong(4),it.getInt(5),it.getInt(6) == 1) else null
    }

    suspend fun next(context: Context, cutoff: Long): TopicBatch? = HarnessStore.locked(context) { db ->
        val rows = db.rawQuery("SELECT m.id FROM ambient_memory m WHERE m.ended_at<=? AND NOT EXISTS (SELECT 1 FROM memory_topic_source s WHERE s.memory_id=m.id) AND NOT EXISTS (SELECT 1 FROM memory_topic_standalone u WHERE u.memory_id=m.id) ORDER BY m.started_at,m.rowid LIMIT ?", arrayOf(cutoff.toString(), TOPIC_BATCH_SIZE.toString())).use { c ->
            buildList { while(c.moveToNext()) add(checkNotNull(MemoryStore.read(db,c.getString(0)))) }
        }
        if (rows.isEmpty()) return@locked null
        val zone = java.time.ZoneId.systemDefault()
        val firstDay = java.time.Instant.ofEpochMilli(rows.first().startedAt).atZone(zone).toLocalDate()
        val selected = mutableListOf<MemorySegment>()
        var length = 0
        for (row in rows) {
            if (selected.isNotEmpty() && (java.time.Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDate() != firstDay || length + row.text.length > 20_000 || row.startedAt - selected.maxOf { it.endedAt } >= TOPIC_GAP_MILLIS)) break
            selected += row
            length += row.text.length
        }
        val first = selected.first()
        val candidate = db.rawQuery("SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1", null).use {
            if(it.moveToFirst()) topic(db,it.getString(0)) else null
        }?.takeIf { !it.closed && java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == firstDay }
        fun evidenceRows(order: String, limit: Int): List<MemorySegment> {
            if (candidate == null) return emptyList()
            return db.rawQuery(
                "SELECT m.id FROM ambient_memory m JOIN memory_topic_source s ON s.memory_id=m.id WHERE s.topic_id=? ORDER BY m.started_at $order,m.rowid $order LIMIT ?",
                arrayOf(candidate.id, limit.toString())).use { c ->
                buildList { while (c.moveToNext()) add(checkNotNull(MemoryStore.read(db, c.getString(0)))) }
            }
        }
        val recent = evidenceRows("DESC", 12).reversed()
        val lastAssignedTopic = db.rawQuery("""
            SELECT s.topic_id FROM ambient_memory m
            LEFT JOIN memory_topic_source s ON s.memory_id=m.id
            LEFT JOIN memory_topic_standalone u ON u.memory_id=m.id
            WHERE s.memory_id IS NOT NULL OR u.memory_id IS NOT NULL
            ORDER BY m.started_at DESC,m.rowid DESC LIMIT 1
        """.trimIndent(), null).use { if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null }
        val previous = candidate?.takeIf { it.id == lastAssignedTopic && first.startedAt >= (recent.lastOrNull()?.startedAt ?: it.endedAt) && first.startedAt - it.endedAt < TOPIC_GAP_MILLIS }
        val evidence = if (previous == null) emptyList()
            else (evidenceRows("ASC", 3) + recent).distinctBy { it.id }
        TopicBatch(selected, previous, evidence)
    }

    suspend fun commit(context: Context, batch: TopicBatch, drafts: List<TopicDraft>) = HarnessStore.locked(context) { db ->
        validateTopicDrafts(batch, drafts)
        db.inTransaction {
            val assigned = batch.memories.any { row -> rawQuery("SELECT 1 FROM memory_topic_source WHERE memory_id=? UNION ALL SELECT 1 FROM memory_topic_standalone WHERE memory_id=?", arrayOf(row.id,row.id)).use { it.moveToFirst() } }
            if (assigned) return@inTransaction
            if(drafts.first().continues) {
                val previous = checkNotNull(batch.previous)
                check(topic(this,previous.id)?.let { !it.closed && it.revision == previous.revision } == true)
                rawQuery("SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1", null).use {
                    check(it.moveToFirst() && it.getString(0) == previous.id)
                }
            }
            val sources = batch.memories.associateBy { it.id }
            drafts.forEach { draft ->
                val rows = draft.sources.map { sources.getValue(it) }
                if (draft.standalone) {
                    rows.forEach { execSQL("INSERT INTO memory_topic_standalone(memory_id) VALUES (?)", arrayOf(it.id)) }
                    return@forEach
                }
                val prior = batch.previous?.takeIf { draft.continues }
                val id = prior?.id ?: rows.first().id
                val start = prior?.startedAt ?: rows.minOf { it.startedAt }
                val end = maxOf(prior?.endedAt ?: 0, rows.maxOf { it.endedAt })
                execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision) VALUES (?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET ended_at=excluded.ended_at,revision=excluded.revision",
                    arrayOf(id,"","",start,end,(prior?.revision ?: 0)+1))
                rows.forEach { execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES (?,?)", arrayOf(it.id,id)) }
            }
            execSQL("UPDATE memory_topic SET closed=1 WHERE closed=0 AND id != (SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1)")
        }
        changes.value++
    }

    suspend fun timeline(context: Context, before: Long = Long.MAX_VALUE, beforeId: String = "\uffff", day: MemoryDay? = null): List<MemoryTimelineEntry> = HarnessStore.locked(context) { db ->
        val after = day?.start ?: 0L
        val until = day?.end ?: Long.MAX_VALUE
        db.rawQuery("""
            SELECT entry_id, started_at, source_id, kind FROM (
                SELECT 'topic-' || t.id AS entry_id, MAX(t.started_at,CAST(? AS INTEGER)) AS started_at, t.id AS source_id, 1 AS kind FROM memory_topic t
                WHERE t.ended_at>=? AND t.started_at<? AND EXISTS (SELECT 1 FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id WHERE s.topic_id=t.id AND m.started_at>=? AND m.started_at<?)
                UNION ALL
                SELECT 'raw-' || m.id AS entry_id, m.started_at, m.id AS source_id, 0 AS kind FROM ambient_memory m
                WHERE m.started_at>=? AND m.started_at<? AND NOT EXISTS (SELECT 1 FROM memory_topic_source s WHERE s.memory_id=m.id)
            ) WHERE started_at < CAST(? AS INTEGER) OR (started_at = CAST(? AS INTEGER) AND entry_id < ?)
            ORDER BY started_at DESC, entry_id DESC LIMIT 50
        """.trimIndent(), arrayOf(after.toString(),after.toString(),until.toString(),after.toString(),until.toString(),after.toString(),until.toString(),before.toString(),before.toString(),beforeId)).use { c ->
            buildList {
                while(c.moveToNext()) {
                    val id=c.getString(2)
                    if(c.getInt(3)==0) {
                        val memory=checkNotNull(MemoryStore.read(db,id))
                        add(MemoryTimelineEntry(c.getString(0),memory.startedAt,memory=memory,hiddenByShortFilter=isSingleCharacterMemory(memory.text)))
                    } else {
                        val original=checkNotNull(topic(db,id))
                        val clipped=original.startedAt < after || original.endedAt > until
                        val topic=original.copy(startedAt=maxOf(original.startedAt,after),endedAt=minOf(original.endedAt,until),
                            title=if(clipped) "" else original.title,summary=if(clipped) "" else original.summary)
                        val hidden=db.rawQuery("SELECT m.text FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id WHERE s.topic_id=? AND m.started_at>=? AND m.started_at<?",arrayOf(id,after.toString(),until.toString())).use { rows ->
                            var allShort=true
                            while(rows.moveToNext()) if(!isSingleCharacterMemory(rows.getString(0))) { allShort=false; break }
                            allShort
                        }
                        add(MemoryTimelineEntry(c.getString(0),topic.startedAt,topic=topic,hiddenByShortFilter=hidden))
                    }
                }
            }
        }
    }
    suspend fun sources(context: Context, id: String, limit: Int, day: MemoryDay? = null): List<MemorySegment> = HarnessStore.locked(context) { db ->
        require(limit > 0)
        db.rawQuery("SELECT m.id FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id WHERE s.topic_id=? AND m.started_at>=? AND m.started_at<? ORDER BY m.started_at,m.id LIMIT ?", arrayOf(id,(day?.start ?: 0L).toString(),(day?.end ?: Long.MAX_VALUE).toString(),limit.toString())).use { c ->
            buildList { while(c.moveToNext()) add(checkNotNull(MemoryStore.read(db,c.getString(0)))) }
        }
    }
}

internal fun validateTopicDrafts(batch: TopicBatch, drafts: List<TopicDraft>) {
    require(drafts.isNotEmpty() && drafts.size <= batch.memories.size)
    require(drafts.flatMap { it.sources } == batch.memories.map { it.id }) { "Sources must partition the input in chronological order" }
    drafts.forEachIndexed { index, draft ->
        require(draft.sources.isNotEmpty())
        val rows = draft.sources.map { id -> batch.memories.first { it.id == id } }
        require(!draft.standalone || !draft.continues) { "Standalone memories cannot continue a topic" }
        if (draft.standalone) return@forEachIndexed
        var end = rows.first().endedAt
        rows.drop(1).forEach {
            require(it.startedAt - end < TOPIC_GAP_MILLIS) { "A topic cannot cross a gap of five minutes" }
            end = maxOf(end, it.endedAt)
        }
        require(!draft.continues || (index == 0 && batch.previous != null && !batch.previous.closed &&
            batch.memories.first().startedAt >= (batch.context.maxOfOrNull { it.startedAt } ?: batch.previous.endedAt) &&
            batch.memories.first().startedAt - batch.previous.endedAt < TOPIC_GAP_MILLIS &&
            java.time.Instant.ofEpochMilli(batch.memories.first().startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate() ==
                java.time.Instant.ofEpochMilli(batch.previous.startedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate()))
    }
}
