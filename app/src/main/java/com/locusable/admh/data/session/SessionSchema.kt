package com.locusable.admh.data.session

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.domain.query.QueryWindow
import org.json.JSONObject

internal fun SQLiteDatabase.createSessionTables() {
    execSQL("CREATE TABLE harness_session (id TEXT PRIMARY KEY NOT NULL, created_at INTEGER NOT NULL, closed_at INTEGER)")
    execSQL("""CREATE TABLE harness_run (
        id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL REFERENCES harness_session(id),
        source_id TEXT NOT NULL UNIQUE, source_revision INTEGER NOT NULL, input_count INTEGER NOT NULL,
        state TEXT NOT NULL, task TEXT NOT NULL DEFAULT '{}', proposal TEXT,
        created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE harness_event (
        position INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES harness_session(id),
        run_id TEXT NOT NULL REFERENCES harness_run(id), payload TEXT NOT NULL,
        session_index INTEGER NOT NULL, context_order INTEGER, dialogue_checkpoint INTEGER NOT NULL DEFAULT 0)""")
    execSQL("CREATE INDEX harness_event_session ON harness_event(session_id, position)")
    createModelJournalIndexes()
    execSQL("""CREATE TABLE harness_call (
        sequence INTEGER PRIMARY KEY AUTOINCREMENT, run_id TEXT NOT NULL REFERENCES harness_run(id),
        call_id TEXT NOT NULL, name TEXT NOT NULL, arguments TEXT NOT NULL, result TEXT, decision_position INTEGER,
        reuse_key TEXT, UNIQUE(run_id, call_id))""")
    createReusableReadIndex()
    execSQL("""CREATE TABLE harness_read (
        run_id TEXT NOT NULL REFERENCES harness_run(id), note_id TEXT NOT NULL,
        revision INTEGER NOT NULL, ranges TEXT NOT NULL, PRIMARY KEY(run_id, note_id))""")
    createCardChangeHistory()
}

private fun SQLiteDatabase.createCardChangeHistory() {
    // Committed card changes remain undoable after their conversation is cleared.
    execSQL("""CREATE TABLE harness_change (
        id TEXT PRIMARY KEY NOT NULL, run_id TEXT NOT NULL, call_id TEXT NOT NULL,
        snapshots TEXT NOT NULL, operation_key TEXT NOT NULL, request TEXT NOT NULL,
        created_at INTEGER NOT NULL, undone INTEGER NOT NULL DEFAULT 0, UNIQUE(run_id, operation_key))""")
    execSQL("CREATE INDEX harness_change_run ON harness_change(run_id, created_at)")
}

internal fun SQLiteDatabase.detachCardChangeHistory() {
    execSQL("ALTER TABLE harness_change RENAME TO previous_harness_change")
    execSQL("DROP INDEX harness_change_run")
    createCardChangeHistory()
    execSQL("""INSERT INTO harness_change (id, run_id, call_id, snapshots, operation_key, request, created_at, undone)
        SELECT id, run_id, call_id, snapshots, operation_key, request, created_at, undone FROM previous_harness_change""")
    execSQL("DROP TABLE previous_harness_change")
}

internal fun SQLiteDatabase.createReusableReadIndex() {
    execSQL("CREATE INDEX harness_call_reuse ON harness_call(run_id, name, reuse_key) WHERE reuse_key IS NOT NULL")
}

internal const val MODEL_QUESTION = "json_extract(payload, '$.role')='user' AND json_type(payload, '$.clarificationAnswer') IS NULL"
internal const val MODEL_SKILL = "json_extract(payload, '$.role')='tool' AND json_extract(payload, '$.tool')='skill'"
internal const val COMPACTION_END = "json_extract(payload, '$.compaction')='end' AND json_type(payload, '$.historyTokens') IS NULL"
private const val QUERY_CONTENT = "json_extract(payload, '$.content')"
internal val STORED_QUERY_RANGE = "json_extract($QUERY_CONTENT, '$.query_range')"
internal val MODEL_QUERY_RANGE = """
    json_extract(payload, '$.role')='tool'
    AND json_extract(payload, '$.tool') IN (${QueryWindow.searchTools.joinToString { "'$it'" }})
    AND CASE WHEN json_valid($QUERY_CONTENT) THEN
        json_extract($QUERY_CONTENT, '$.status')='ok'
        AND json_type($QUERY_CONTENT, '$.event_position') IS NULL
        AND json_type($QUERY_CONTENT, '$.query_range')='object'
    ELSE 0 END
""".trimIndent()

private fun SQLiteDatabase.createModelJournalIndexes() {
    execSQL("CREATE UNIQUE INDEX harness_event_sequence ON harness_event(session_id, session_index)")
    execSQL("CREATE UNIQUE INDEX harness_event_context ON harness_event(session_id, context_order) WHERE context_order IS NOT NULL")
    execSQL("CREATE INDEX harness_event_question ON harness_event(session_id, position) WHERE $MODEL_QUESTION")
    execSQL("CREATE INDEX harness_event_skill ON harness_event(run_id, position) WHERE $MODEL_SKILL")
    execSQL("CREATE INDEX harness_event_query_range ON harness_event(session_id, position) WHERE $MODEL_QUERY_RANGE")
    execSQL("CREATE INDEX harness_event_run ON harness_event(run_id, position)")
    execSQL("CREATE INDEX harness_event_compaction_end ON harness_event(session_id, position) WHERE $COMPACTION_END")
    execSQL("CREATE INDEX harness_event_request_context ON harness_event(session_id, position) WHERE json_type(payload, '$.requestContext') = 'object'")
}

internal fun SQLiteDatabase.indexModelJournal() {
    execSQL("ALTER TABLE harness_event ADD COLUMN session_index INTEGER NOT NULL DEFAULT -1")
    execSQL("ALTER TABLE harness_event ADD COLUMN context_order INTEGER")
    execSQL("ALTER TABLE harness_event ADD COLUMN dialogue_checkpoint INTEGER NOT NULL DEFAULT 0")
    execSQL("""CREATE TEMP TABLE model_event_sequence AS
        SELECT position, row_number() OVER (PARTITION BY session_id ORDER BY position) - 1 AS sequence FROM harness_event""")
    execSQL("CREATE UNIQUE INDEX model_event_sequence_position ON model_event_sequence(position)")
    execSQL("""UPDATE harness_event SET session_index=(SELECT sequence FROM model_event_sequence WHERE position=harness_event.position)""")
    execSQL("DROP TABLE model_event_sequence")
    execSQL("""UPDATE harness_event SET context_order=session_index
        WHERE json_type(payload, '$.compaction') IS NULL AND json_type(payload, '$.skill_catalog') IS NULL
        AND json_type(payload, '$.model_request_attempt') IS NULL AND json_type(payload, '$.turn_end') IS NULL
        AND json_type(payload, '$.surface_replace') IS NULL""")
    createModelJournalIndexes()
    val replacements = rawQuery("""SELECT session_id, session_index, json_extract(payload, '$.surface_replace') FROM harness_event
        WHERE json_type(payload, '$.surface_replace')='object' ORDER BY position""", null).use { rows ->
        buildList { while (rows.moveToNext()) add(Triple(rows.getString(0), rows.getInt(1), JSONObject(rows.getString(2)))) }
    }
    for ((session, index, replacement) in replacements) replaceModelEvents(session, index, replacement)
}

internal fun SQLiteDatabase.replaceModelEvents(session: String, index: Int, replacement: JSONObject) {
    // Keep journal indices stable while placing the replacement at its first source's model order.
    val sources = replacement.getJSONArray("sources")
    val (order, startsWithDialogue) = rawQuery("""SELECT context_order, ($MODEL_QUESTION OR dialogue_checkpoint=1)
        FROM harness_event WHERE session_id=? AND session_index=?""",
        arrayOf(session, replacement.getInt("start").toString())).use { row ->
        check(row.moveToFirst() && !row.isNull(0))
        row.getInt(0) to (row.getInt(1) != 0)
    }
    val dialogueCheckpoint = replacement.optBoolean("dialogue_checkpoint") ||
        (startsWithDialogue && replacement.getJSONObject("message").optString("role") in setOf("user", "assistant"))
    val removed = compileStatement("""UPDATE harness_event SET context_order=NULL WHERE session_id=?
        AND session_index IN (SELECT value FROM json_each(?)) AND context_order IS NOT NULL""").use { change ->
        change.bindString(1, session)
        change.bindString(2, sources.toString())
        change.executeUpdateDelete()
    }
    check(removed == sources.length())
    execSQL("UPDATE harness_event SET context_order=?, dialogue_checkpoint=? WHERE session_id=? AND session_index=?",
        arrayOf<Any>(order, if (dialogueCheckpoint) 1 else 0, session, index))
}
