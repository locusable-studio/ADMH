package com.locusable.admh.data.session

import android.database.sqlite.SQLiteDatabase

internal fun SQLiteDatabase.createSessionTables() {
    execSQL("CREATE TABLE harness_session (id TEXT PRIMARY KEY NOT NULL, created_at INTEGER NOT NULL, closed_at INTEGER)")
    execSQL("""CREATE TABLE harness_run (
        id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL REFERENCES harness_session(id),
        source_id TEXT NOT NULL UNIQUE, source_revision INTEGER NOT NULL, input_count INTEGER NOT NULL,
        state TEXT NOT NULL, task TEXT NOT NULL DEFAULT '{}', proposal TEXT,
        created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)""")
    execSQL("""CREATE TABLE harness_event (
        position INTEGER PRIMARY KEY AUTOINCREMENT, session_id TEXT NOT NULL REFERENCES harness_session(id),
        run_id TEXT NOT NULL REFERENCES harness_run(id), payload TEXT NOT NULL)""")
    execSQL("CREATE INDEX harness_event_session ON harness_event(session_id, position)")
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
