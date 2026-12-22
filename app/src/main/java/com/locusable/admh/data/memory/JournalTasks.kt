package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase

internal data class JournalTask(
    val id: String, val at: Long, val title: String, val description: String,
    val eventTitle: String?, val revision: Int, val done: Boolean,
    val matchExcerpt: String? = null,
)

internal data class TaskPage(val tasks: List<JournalTask>, val open: Int, val completed: Int)

internal fun JournalStore.openTaskCount(db: SQLiteDatabase): Int =
    db.rawQuery("SELECT count(*) FROM block WHERE kind='todo' AND done=0", null).use {
        it.moveToFirst()
        it.getInt(0)
    }

// A task may be nested below multiple topics. Follow its ancestors to the original event.
private const val eventId = """(
    WITH RECURSIVE chain(record_key,parent_id) AS (
        SELECT record_key,parent_id FROM block WHERE record_key=t.parent_id
        UNION SELECT b.record_key,b.parent_id FROM block b JOIN chain c ON b.record_key=c.parent_id
    ) SELECT record_key FROM chain WHERE parent_id IS NULL
)"""

private const val description = """CASE WHEN t.parent_id IS NULL AND trim(t.body)='' THEN coalesce((
    SELECT substr(m.text,1,160) FROM block_source s JOIN ambient_memory m ON s.memory_id=m.record_key
    WHERE s.block_id=t.record_key AND trim(m.text)<>'' ORDER BY m.started_at,m.record_key LIMIT 1
),'') ELSE t.body END"""

internal fun JournalTask.forDisplay(pages: List<JournalPage>, eventPages: List<JournalPage>, term: String): JournalTask? {
    val current = copy(
        title = title.journalText(pages),
        description = description.journalText(pages),
        eventTitle = eventTitle?.journalText(eventPages),
    )
    if (term.isEmpty() || current.title.contains(term, true) || current.eventTitle?.contains(term, true) == true ||
        current.eventTitle == null && current.description.contains(term, true)) return current
    // Only show an extra line if the two visible fields don't explain the result.
    val match = listOfNotNull(current.description, title, eventTitle, description)
        .firstOrNull { it.plainJournalText().contains(term, true) } ?: return null
    return current.copy(matchExcerpt = match.plainJournalText())
}

internal fun JournalStore.taskPage(db: SQLiteDatabase, done: Boolean, query: String, limit: Int): TaskPage {
    require(limit > 0)
    val term = query.trim()
    val searching = term.isNotEmpty()
    var open = 0
    var completed = 0
    if (!searching) db.rawQuery("SELECT done,count(*) FROM block WHERE kind='todo' GROUP BY done", null).use {
        while (it.moveToNext()) {
            if (it.getInt(0) == 1) completed = it.getInt(1) else open = it.getInt(1)
        }
    }
    // SQLite lower() cannot reproduce Kotlin's Unicode case folding. Only prefilter literal terms.
    val literal = searching && term.none { it.lowercaseChar() != it.uppercaseChar() }
    val filter = when {
        !searching -> "AND t.done=?"
        !literal -> ""
        else -> """
        AND (instr(replace(replace(t.title,'[[',''),']]',''), ?1) > 0
          OR instr(replace(replace($description,'[[',''),']]',''), ?1) > 0
          OR instr(replace(replace(e.title,'[[',''),']]',''), ?1) > 0
          OR EXISTS (SELECT 1 FROM block_page l JOIN page_alias a ON a.page_id=l.page_id
              WHERE l.block_id IN (t.record_key,e.record_key) AND l.origin!='excluded'))
        """
    }
    val args = when {
        !searching -> arrayOf(if (done) "1" else "0", limit.toString())
        literal -> arrayOf(term)
        else -> emptyArray()
    }
    val tasks = mutableListOf<JournalTask>()
    db.rawQuery("""
        SELECT t.record_key,t.occurred_at,t.title,$description AS description,e.title AS event_title,t.revision,t.done,e.record_key AS event_id
        FROM block t LEFT JOIN block e ON e.record_key=$eventId
        WHERE t.kind='todo' $filter
        ORDER BY t.occurred_at DESC,coalesce(e.rowid,t.rowid) DESC,t.rowid ASC
        ${if (searching) "" else "LIMIT ?"}
    """, args).use { c ->
        while (c.moveToNext()) {
            val batch = buildList {
                do {
                    val task = JournalTask(c.getString(0), c.getLong(1), c.getString(2), c.getString(3),
                        c.getString(4), c.getInt(5), c.getInt(6) == 1)
                    add(task to c.getString(7))
                } while (size < 200 && c.moveToNext())
            }
            val names = db.namesForBlocks(batch.flatMap { (task, event) -> listOfNotNull(task.id, event) })
            for ((task, event) in batch) {
                val row = task.forDisplay(names[task.id].orEmpty(), names[event].orEmpty(), term) ?: continue
                if (searching) {
                    if (row.done) completed++ else open++
                }
                if (row.done == done && tasks.size < limit) tasks.add(row)
            }
        }
    }
    return TaskPage(tasks, open, completed)
}
