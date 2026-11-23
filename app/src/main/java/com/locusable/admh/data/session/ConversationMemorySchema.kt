package com.locusable.admh.data.session

import android.database.sqlite.SQLiteDatabase

internal fun SQLiteDatabase.createConversationMemory() {
    execSQL("""CREATE TABLE IF NOT EXISTS conversation_memory (
        id INTEGER PRIMARY KEY CHECK (id = 1),
        text TEXT NOT NULL, through_position INTEGER NOT NULL, revision INTEGER NOT NULL,
        content_offset INTEGER NOT NULL DEFAULT 0,
        rejected_through INTEGER, rejected_offset INTEGER NOT NULL DEFAULT 0,
        rejection_count INTEGER NOT NULL DEFAULT 0, rejection_error TEXT
    )""")
}
