package com.locusable.admh.data.memory

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.memory.MemoryDay
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.domain.memory.MemoryTimelineEntry
import com.locusable.admh.domain.memory.MemoryTopic
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_ROWS
import com.locusable.admh.domain.memory.SUMMARY_BATCH_MAX_CHARACTERS
import com.locusable.admh.domain.memory.TOPIC_SILENCE_MILLIS
import com.locusable.admh.domain.memory.TopicBatch
import com.locusable.admh.domain.memory.deferredTailStart
import com.locusable.admh.domain.memory.TopicDraft
import com.locusable.admh.domain.memory.isSingleCharacterMemory
import com.locusable.admh.domain.memory.validateTopicDrafts
import com.locusable.admh.domain.text.hasTranscriptContent
import kotlinx.coroutines.flow.MutableStateFlow

internal fun SQLiteDatabase.createStandaloneMemories() {
    execSQL("CREATE TABLE memory_topic_standalone (memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE, dissolve_token TEXT)")
    createStandaloneRegroupProtection()
}

internal fun SQLiteDatabase.createStandaloneRegroupProtection() {
    execSQL("""
        CREATE TRIGGER memory_topic_source_invalidate_dissolve_insert
        AFTER INSERT ON memory_topic_source
        BEGIN
            UPDATE memory_topic_standalone SET dissolve_token=NULL WHERE memory_id=NEW.memory_id;
        END
    """.trimIndent())
    execSQL("""
        CREATE TRIGGER memory_topic_source_invalidate_dissolve_update
        AFTER UPDATE OF memory_id, topic_id ON memory_topic_source
        WHEN OLD.memory_id<>NEW.memory_id OR OLD.topic_id<>NEW.topic_id
        BEGIN
            UPDATE memory_topic_standalone SET dissolve_token=NULL WHERE memory_id=NEW.memory_id;
        END
    """.trimIndent())
}

internal fun SQLiteDatabase.createDeferredTopicTail() {
    execSQL("CREATE TABLE memory_topic_deferred_tail (id INTEGER PRIMARY KEY CHECK(id=1), sources TEXT NOT NULL)")
}

internal fun SQLiteDatabase.createMemoryTopics() {
    execSQL("CREATE TABLE memory_topic (id TEXT PRIMARY KEY NOT NULL, title TEXT NOT NULL, summary TEXT NOT NULL, started_at INTEGER NOT NULL, ended_at INTEGER NOT NULL, revision INTEGER NOT NULL, closed INTEGER NOT NULL DEFAULT 0, provisional_title TEXT NOT NULL DEFAULT '')")
    execSQL("CREATE INDEX memory_topic_time ON memory_topic(started_at, id)")
    execSQL("CREATE TABLE memory_topic_source (memory_id TEXT PRIMARY KEY NOT NULL REFERENCES ambient_memory(id) ON DELETE CASCADE, topic_id TEXT NOT NULL REFERENCES memory_topic(id) ON DELETE CASCADE)")
    execSQL("CREATE INDEX memory_topic_source_topic ON memory_topic_source(topic_id, memory_id)")
}

internal object MemoryTopics {
    val changes = MutableStateFlow(0L)

    internal fun sourceIds(db: SQLiteDatabase, id: String): List<String> = db.rawQuery("""
        SELECT m.id FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id
        WHERE s.topic_id=? ORDER BY m.started_at,m.rowid
    """.trimIndent(), arrayOf(id)).use { cursor ->
        buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

    suspend fun regroupSources(context: Context, original: MemoryTopic): List<MemorySegment> =
        SessionStore.locked(context) { db ->
            check(original.closed && topic(db, original.id) == original)
            sourceIds(db, original.id).map { checkNotNull(MemoryStore.read(db, it)) }
        }

    suspend fun commitRegroup(context: Context, original: MemoryTopic, rows: List<MemorySegment>, drafts: List<TopicDraft>) {
        require(drafts.size >= 2)
        validateTopicDrafts(TopicBatch(rows, null, emptyList()), drafts)
        SessionStore.locked(context) { db -> db.inTransaction {
            check(original.closed && topic(this, original.id) == original)
            check(sourceIds(this, original.id) == rows.map { it.id })
            val byId = rows.associateBy { it.id }
            execSQL("DELETE FROM memory_topic_source WHERE topic_id=?", arrayOf(original.id))
            execSQL("DELETE FROM memory_topic_draft WHERE topic_id=?", arrayOf(original.id))
            drafts.forEachIndexed { index, draft ->
                val sources = draft.sources.map(byId::getValue)
                val start = sources.first().startedAt
                val end = sources.maxOf { it.endedAt }
                val id = if (index == 0) original.id else sources.first().id
                if (index == 0) {
                    execSQL("UPDATE memory_topic SET title='',summary='',started_at=?,ended_at=?,revision=revision+1,provisional_title=? WHERE id=?",
                        arrayOf(start, end, draft.provisionalTitle, id))
                } else {
                    execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed,provisional_title) VALUES (?,'','',?,?,1,1,?)",
                        arrayOf(id, start, end, draft.provisionalTitle))
                }
                sources.forEach { execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES (?,?)", arrayOf(it.id,id)) }
            }
            val included = drafts.flatMap { it.sources }.toSet()
            rows.filterNot { it.id in included }.forEach {
                execSQL("INSERT INTO memory_topic_standalone(memory_id) VALUES (?)", arrayOf(it.id))
            }
        } }
        changes.value++
    }

    internal fun topic(db: SQLiteDatabase, id: String): MemoryTopic? = db.rawQuery(
        "SELECT id,title,summary,started_at,ended_at,revision,closed,provisional_title FROM memory_topic WHERE id=?", arrayOf(id)).use {
        if (it.moveToFirst()) MemoryTopic(it.getString(0),it.getString(1),it.getString(2),it.getLong(3),it.getLong(4),it.getInt(5),it.getInt(6) == 1,it.getString(7)) else null
    }

    suspend fun next(context: Context, cutoff: Long): TopicBatch? = SessionStore.locked(context) { db ->
        val rows = db.rawQuery("SELECT m.id FROM ambient_memory m WHERE m.ended_at<=? AND NOT EXISTS (SELECT 1 FROM memory_topic_source s WHERE s.memory_id=m.id) AND NOT EXISTS (SELECT 1 FROM memory_topic_standalone u WHERE u.memory_id=m.id) ORDER BY m.started_at,m.rowid LIMIT ?", arrayOf(cutoff.toString(), (SUMMARY_BATCH_MAX_ROWS + 1).toString())).use { c ->
            buildList { while(c.moveToNext()) add(checkNotNull(MemoryStore.read(db,c.getString(0)))) }
        }
        if (rows.isEmpty()) return@locked null
        val zone = java.time.ZoneId.systemDefault()
        val firstDay = java.time.Instant.ofEpochMilli(rows.first().startedAt).atZone(zone).toLocalDate()
        val selected = mutableListOf<MemorySegment>()
        var length = 0
        var coveredThrough = db.latestDialogueEnd(rows.first().startedAt) ?: rows.first().startedAt
        val startsAfterSilence = rows.first().startedAt - coveredThrough >= TOPIC_SILENCE_MILLIS
        var endsAtSilence = false
        for (row in rows) {
            if (selected.isNotEmpty()) {
                endsAtSilence = row.startedAt - coveredThrough >= TOPIC_SILENCE_MILLIS &&
                    row.startedAt - (db.latestDialogueEnd(row.startedAt) ?: coveredThrough) >= TOPIC_SILENCE_MILLIS
                if (endsAtSilence || selected.size == SUMMARY_BATCH_MAX_ROWS ||
                    java.time.Instant.ofEpochMilli(row.startedAt).atZone(zone).toLocalDate() != firstDay ||
                    length + row.text.length > SUMMARY_BATCH_MAX_CHARACTERS) break
            }
            selected += row
            length += row.text.length
            coveredThrough = maxOf(coveredThrough, row.endedAt)
        }
        if (selected.size == rows.size) {
            endsAtSilence = cutoff - maxOf(coveredThrough, db.latestDialogueEnd(cutoff) ?: coveredThrough) >= TOPIC_SILENCE_MILLIS
        }
        val first = selected.first()
        val candidate = db.rawQuery("SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1", null).use {
            if(it.moveToFirst()) topic(db,it.getString(0)) else null
        }?.takeIf { !startsAfterSilence && !it.closed && java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == firstDay }
        fun evidenceRows(order: String, limit: Int): List<MemorySegment> {
            if (candidate == null) return emptyList()
            return db.rawQuery(
                "SELECT m.id FROM ambient_memory m JOIN memory_topic_source s ON s.memory_id=m.id WHERE s.topic_id=? ORDER BY m.started_at $order,m.rowid $order LIMIT ?",
                arrayOf(candidate.id, limit.toString())).use { c ->
                buildList { while (c.moveToNext()) add(checkNotNull(MemoryStore.read(db, c.getString(0)))) }
            }
        }
        val recent = evidenceRows("DESC", 12).reversed()
                val previous = candidate?.takeIf {
            first.startedAt >= (recent.lastOrNull()?.startedAt ?: it.endedAt) &&
                first.startedAt - it.endedAt < TOPIC_SILENCE_MILLIS
        }
        fun interveningRows(newestFirst: Boolean, limit: Int): List<MemorySegment> {
            if (previous == null || recent.isEmpty()) return emptyList()
            val order = if (newestFirst) "DESC" else "ASC"
            return db.rawQuery("""
                SELECT m.id FROM ambient_memory m
                WHERE (m.started_at,m.rowid) > (SELECT started_at,rowid FROM ambient_memory WHERE id=?)
                  AND (m.started_at,m.rowid) < (SELECT started_at,rowid FROM ambient_memory WHERE id=?)
                ORDER BY m.started_at $order,m.rowid $order LIMIT ?
            """.trimIndent(), arrayOf(recent.last().id, first.id, limit.toString())).use { cursor ->
                buildList { while (cursor.moveToNext()) add(checkNotNull(MemoryStore.read(db, cursor.getString(0)))) }
            }
        }
        val interveningLimit = SUMMARY_BATCH_MAX_ROWS
        val firstRows = interveningRows(newestFirst = false, interveningLimit + 1)
        val complete = firstRows.size <= interveningLimit && firstRows.sumOf { it.text.length.toLong() } <= SUMMARY_BATCH_MAX_CHARACTERS
        val intervening = if (complete) firstRows else {
            val edges = firstRows.take(12) + interveningRows(newestFirst = true, 12).asReversed()
            edges.distinctBy { it.id }.map { it.copy(text = it.text.take(500)) }
        }
        val evidence = if (previous == null) emptyList()
            else (evidenceRows("ASC", 3) + recent).distinctBy { it.id }
        val cutoffDay = java.time.Instant.ofEpochMilli(cutoff).atZone(zone).toLocalDate()
        TopicBatch(selected, previous, evidence, intervening, complete, endsAtSilence, startsAfterSilence,
            canDeferTail = selected.size == rows.size && cutoffDay == firstDay,
            overflow = rows.getOrNull(selected.size)?.takeIf {
                !endsAtSilence && java.time.Instant.ofEpochMilli(it.startedAt).atZone(zone).toLocalDate() == firstDay
            })
    }

    enum class TailReuse { WAITING, FINALIZED, MADE_ROOM }

    suspend fun reuseDeferredTail(context: Context, batch: TopicBatch): TailReuse? = SessionStore.locked(context) { db ->
        val result = db.inTransaction {
            val saved = deferredTail()
            if (saved.isEmpty() || saved != batch.memories.map { it.id }) return@inTransaction null
            if (!batch.endsAtSilence && batch.canDeferTail) return@inTransaction TailReuse.WAITING

            val overflow = batch.overflow
            if (overflow != null) {
                var chars = batch.memories.sumOf { it.text.length.toLong() } + overflow.text.length
                var released = 0
                while (released < saved.size && (saved.size - released >= SUMMARY_BATCH_MAX_ROWS ||
                        chars > SUMMARY_BATCH_MAX_CHARACTERS)) {
                    chars -= batch.memories[released].text.length
                    markStandalone(saved[released++])
                }
                writeDeferredTail(saved.drop(released))
                return@inTransaction TailReuse.MADE_ROOM
            }
            saved.forEach { markStandalone(it) }
            writeDeferredTail(emptyList())
            if (batch.endsAtSilence) closeThrough(batch.memories.maxOf { it.endedAt })
            TailReuse.FINALIZED
        }
        if (result == TailReuse.FINALIZED || result == TailReuse.MADE_ROOM) changes.value++
        result
    }

    private fun SQLiteDatabase.deferredTail(): List<String> =
        rawQuery("SELECT sources FROM memory_topic_deferred_tail WHERE id=1", null).use {
            if (!it.moveToFirst()) emptyList()
            else org.json.JSONArray(it.getString(0)).let { ids -> List(ids.length(), ids::getString) }
        }

    private fun SQLiteDatabase.writeDeferredTail(ids: List<String>) {
        if (ids.isEmpty()) execSQL("DELETE FROM memory_topic_deferred_tail WHERE id=1")
        else execSQL("INSERT OR REPLACE INTO memory_topic_deferred_tail(id,sources) VALUES(1,?)",
            arrayOf(org.json.JSONArray(ids).toString()))
    }

    private fun SQLiteDatabase.markStandalone(id: String) {
        execSQL("""INSERT OR IGNORE INTO memory_topic_standalone(memory_id)
            SELECT id FROM ambient_memory WHERE id=?
            AND NOT EXISTS (SELECT 1 FROM memory_topic_source WHERE memory_id=?)""".trimIndent(), arrayOf(id, id))
    }

    suspend fun commit(context: Context, batch: TopicBatch, drafts: List<TopicDraft>, pendingFrom: String? = null, onCommitted: android.database.sqlite.SQLiteDatabase.() -> Unit = {}) = SessionStore.locked(context) { db ->
        validateTopicDrafts(batch, drafts)
        db.inTransaction {
            val assigned = batch.memories.any { row -> rawQuery("SELECT 1 FROM memory_topic_source WHERE memory_id=? UNION ALL SELECT 1 FROM memory_topic_standalone WHERE memory_id=?", arrayOf(row.id, row.id)).use { it.moveToFirst() } }
            if (assigned) { onCommitted(); return@inTransaction }
            if (batch.startsAfterSilence) closeThrough(batch.memories.first().startedAt)
            if(drafts.firstOrNull()?.continues == true) {
                val previous = checkNotNull(batch.previous)
                check(topic(this,previous.id)?.let { !it.closed && it.revision == previous.revision } == true) { "Previous topic changed" }
                rawQuery("SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1", null).use {
                    check(it.moveToFirst() && it.getString(0) == previous.id) { "Previous topic is no longer latest" }
                }
            }
            val sources = batch.memories.associateBy { it.id }
            drafts.forEach { draft ->
                val rows = draft.sources.map { sources.getValue(it) }
                val prior = batch.previous?.takeIf { draft.continues }
                val id = prior?.id ?: rows.first().id
                val start = prior?.startedAt ?: rows.minOf { it.startedAt }
                val end = maxOf(prior?.endedAt ?: 0, rows.maxOf { it.endedAt })
                execSQL("INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,provisional_title) VALUES (?,?,?,?,?,?,?) ON CONFLICT(id) DO UPDATE SET ended_at=excluded.ended_at,revision=excluded.revision,provisional_title=excluded.provisional_title",
                    arrayOf(id,"","",start,end,(prior?.revision ?: 0)+1,draft.provisionalTitle))
                rows.forEach { execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES (?,?)", arrayOf(it.id,id)) }
            }
            val included = drafts.flatMap { it.sources }.toSet()
            val tailStart = batch.deferredTailStart(drafts, pendingFrom)
            batch.memories.take(tailStart).filter { it.id !in included }.forEach { markStandalone(it.id) }
            val tail = batch.memories.drop(tailStart).map { it.id }
            if (tail.isNotEmpty()) writeDeferredTail(tail)
            else {
                val priorTail = deferredTail()
                val pending = priorTail.filterNot(sources::containsKey)
                if (pending.size != priorTail.size) writeDeferredTail(pending)
            }
            execSQL("UPDATE memory_topic SET closed=1 WHERE closed=0 AND id != (SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1)")
            if (batch.endsAtSilence) closeThrough(batch.memories.maxOf { it.endedAt })
            onCommitted()
        }
        changes.value++
    }

    private fun SQLiteDatabase.latestDialogueEnd(before: Long): Long? =
        rawQuery("SELECT MAX(ended_at) FROM ambient_memory WHERE started_at<?", arrayOf(before.toString())).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null
        }

    private fun SQLiteDatabase.closeThrough(endedAt: Long): Int =
        update("memory_topic", android.content.ContentValues().apply { put("closed", 1) },
            "closed=0 AND ended_at<=?", arrayOf(endedAt.toString()))

    suspend fun closeIdleTopics(context: Context, cutoff: Long) = SessionStore.locked(context) { db ->
        val ungroupedStart = db.rawQuery("""
            SELECT m.started_at FROM ambient_memory m
            WHERE m.started_at<?
              AND NOT EXISTS (SELECT 1 FROM memory_topic_source s WHERE s.memory_id=m.id)
              AND NOT EXISTS (SELECT 1 FROM memory_topic_standalone u WHERE u.memory_id=m.id)
            ORDER BY m.started_at LIMIT 1
        """.trimIndent(), arrayOf(cutoff.toString())).use { rows ->
            if (rows.moveToFirst()) rows.getLong(0) else cutoff
        }
        if (db.closeThrough(ungroupedStart - TOPIC_SILENCE_MILLIS) > 0) changes.value++
    }

    suspend fun timeline(context: Context, before: Long = Long.MAX_VALUE, beforeId: String = "\uffff", day: MemoryDay? = null, topicsOnly: Boolean? = null, query: String = ""): List<MemoryTimelineEntry> {
        val after = day?.start ?: 0L
        val until = day?.end ?: Long.MAX_VALUE
        if (topicsOnly == false && (beforeId.startsWith("raw-") || before == Long.MAX_VALUE && beforeId == "\uffff")) {
            return SessionStore.read(context) { db ->
                MemoryStore.timelineOriginals(db, after, until, before, beforeId.removePrefix("raw-"), query).map { memory ->
                    MemoryTimelineEntry("raw-" + memory.id, memory.startedAt, memory = memory, hiddenByShortFilter = isSingleCharacterMemory(memory.text))
                }
            }
        }
        return SessionStore.readSnapshot(context) { db ->
            val mode = when (topicsOnly) { true -> 1; false -> 0; null -> -1 }
            db.rawQuery("""
                SELECT entry_id, started_at, source_id, kind FROM (
                    SELECT 'topic-' || t.id AS entry_id, MAX(t.started_at,CAST(? AS INTEGER)) AS started_at, t.id AS source_id, 1 AS kind FROM memory_topic t
                    WHERE ? != '0' AND t.ended_at>=? AND t.started_at<? AND EXISTS (SELECT 1 FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id WHERE s.topic_id=t.id AND m.started_at>=? AND m.started_at<?)
                    AND (? = '' OR instr(lower(t.title || ' ' || t.provisional_title || ' ' || t.summary), lower(?)) > 0
                        OR EXISTS (SELECT 1 FROM memory_topic_source q JOIN ambient_memory a ON a.id=q.memory_id WHERE q.topic_id=t.id AND a.started_at>=? AND a.started_at<? AND instr(lower(a.text),lower(?))>0))
                    UNION ALL

                    SELECT 'raw-' || m.id AS entry_id, m.started_at, m.id AS source_id, 0 AS kind FROM ambient_memory m
                    WHERE ? != '1' AND m.started_at>=? AND m.started_at<? AND (? = '0' OR NOT EXISTS (SELECT 1 FROM memory_topic_source s WHERE s.memory_id=m.id)) AND (? = '' OR instr(lower(m.text),lower(?))>0)
                ) WHERE started_at < CAST(? AS INTEGER) OR (started_at = CAST(? AS INTEGER) AND entry_id < ?)
                ORDER BY started_at DESC, entry_id DESC LIMIT 50
            """.trimIndent(), arrayOf(after.toString(),mode.toString(),after.toString(),until.toString(),after.toString(),until.toString(),query,query,after.toString(),until.toString(),query,mode.toString(),after.toString(),until.toString(),mode.toString(),query,query,before.toString(),before.toString(),beforeId)).use { c ->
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
                                title=if(clipped) "" else original.title,provisionalTitle=if(clipped) "" else original.provisionalTitle,summary=if(clipped) "" else original.summary)
                            val hidden=db.rawQuery("SELECT m.text FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id WHERE s.topic_id=? AND m.started_at>=? AND m.started_at<?",arrayOf(id,after.toString(),until.toString())).use { rows ->
                                var allShort=true
                                var hasContent=false
                                while(rows.moveToNext()) {
                                    val text=rows.getString(0)
                                    if(hasTranscriptContent(text)) hasContent=true
                                    if(!isSingleCharacterMemory(text)) allShort=false
                                }
                                allShort to hasContent
                            }
                            add(MemoryTimelineEntry(c.getString(0),topic.startedAt,topic=topic,hiddenByShortFilter=hidden.first,hasContent=hidden.second))
                        }
                    }
                }
            }
        }
    }
    suspend fun sources(context: Context, id: String, limit: Int, day: MemoryDay? = null, after: MemorySegment? = null, query: String = ""): List<MemorySegment> = SessionStore.readSnapshot(context) { db ->
        require(limit > 0)
        db.rawQuery("SELECT m.id FROM memory_topic_source s JOIN ambient_memory m ON m.id=s.memory_id WHERE s.topic_id=? AND instr(lower(m.text),lower(?))>0 AND m.started_at>=? AND m.started_at<? AND (m.started_at>? OR (m.started_at=? AND m.id>?)) ORDER BY m.started_at,m.id LIMIT ?", arrayOf(id,query,(day?.start ?: 0L).toString(),(day?.end ?: Long.MAX_VALUE).toString(),(after?.startedAt ?: -1L).toString(),(after?.startedAt ?: -1L).toString(),after?.id.orEmpty(),limit.toString())).use { c ->
            buildList { while(c.moveToNext()) add(checkNotNull(MemoryStore.read(db,c.getString(0)))) }
        }
    }
}
