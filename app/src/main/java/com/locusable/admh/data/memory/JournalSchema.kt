package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import org.json.JSONObject

/** ID is the table-local sequence. record_key preserves file identities, links and pre-upgrade undo data. */
internal object JournalSchema {
    private val tables = linkedMapOf(
        "ambient_memory" to """record_key TEXT NOT NULL UNIQUE,
            session_id TEXT NOT NULL,
            started_at INTEGER NOT NULL,
            ended_at INTEGER NOT NULL,
            text TEXT NOT NULL,
            audio_tags TEXT,
            low_info INTEGER NOT NULL DEFAULT 0,
            speaker_id TEXT REFERENCES speaker_profile(record_key) ON DELETE SET NULL,
            speaker_status TEXT NOT NULL DEFAULT 'disabled',
            speaker_score REAL NOT NULL DEFAULT 0,
            speaker_self_coverage REAL""",
        "speaker_profile" to """record_key TEXT NOT NULL UNIQUE,
            name TEXT NOT NULL,
            embedding TEXT NOT NULL,
            model_version TEXT NOT NULL,
            is_self INTEGER NOT NULL DEFAULT 0,
            created_at INTEGER NOT NULL""",
        "memory_vector" to """memory_id TEXT NOT NULL UNIQUE REFERENCES ambient_memory(record_key) ON DELETE CASCADE,
            version TEXT NOT NULL,
            embedding BLOB NOT NULL""",
        "block" to """record_key TEXT NOT NULL UNIQUE,
            occurred_at INTEGER NOT NULL,
            kind TEXT NOT NULL CHECK(kind IN ('note','todo')),
            title TEXT NOT NULL,
            body TEXT NOT NULL,
            parent_id TEXT REFERENCES block(record_key) ON DELETE SET NULL,
            done INTEGER NOT NULL DEFAULT 0,
            revision INTEGER NOT NULL DEFAULT 0""",
        "page" to """record_key TEXT NOT NULL UNIQUE,
            name TEXT NOT NULL COLLATE NOCASE UNIQUE,
            description TEXT NOT NULL,
            updated_at INTEGER NOT NULL,
            created_at INTEGER""",
        "page_alias" to """page_id TEXT NOT NULL REFERENCES page(record_key) ON DELETE CASCADE,
            name TEXT NOT NULL COLLATE NOCASE UNIQUE,
            created_at INTEGER NOT NULL,
            UNIQUE(page_id, name)""",
        "block_reference" to """source TEXT NOT NULL REFERENCES block(record_key) ON DELETE CASCADE,
            target TEXT NOT NULL REFERENCES block(record_key) ON DELETE CASCADE,
            automatic INTEGER NOT NULL DEFAULT 0,
            UNIQUE(source, target),
            CHECK(source<>target)""",
        "block_page" to """block_id TEXT NOT NULL REFERENCES block(record_key) ON DELETE CASCADE,
            page_id TEXT NOT NULL REFERENCES page(record_key) ON DELETE CASCADE,
            origin TEXT NOT NULL,
            UNIQUE(block_id, page_id)""",
        "block_source" to """block_id TEXT NOT NULL REFERENCES block(record_key) ON DELETE CASCADE,
            memory_id TEXT NOT NULL REFERENCES ambient_memory(record_key) ON DELETE CASCADE,
            UNIQUE(block_id, memory_id)""",
        "journal_pending" to """memory_id TEXT NOT NULL UNIQUE REFERENCES ambient_memory(record_key) ON DELETE CASCADE,
            started_at INTEGER NOT NULL""",
        "journal_summary" to """day_start INTEGER NOT NULL UNIQUE,
            day_end INTEGER NOT NULL,
            content TEXT NOT NULL""",
        "journal_dirty" to """occurred_at INTEGER NOT NULL UNIQUE""",
        "journal_checkpoint" to """fingerprint TEXT NOT NULL UNIQUE,
            created_at INTEGER NOT NULL,
            result TEXT NOT NULL""",
        "journal_chat" to """user INTEGER NOT NULL,
            content TEXT NOT NULL,
            links TEXT NOT NULL,
            steps TEXT NOT NULL,
            created_at INTEGER NOT NULL""",
        "journal_snapshot" to """day_start INTEGER NOT NULL UNIQUE REFERENCES journal_summary(day_start) ON DELETE CASCADE""",
        "journal_retry" to """memory_id TEXT NOT NULL UNIQUE REFERENCES journal_pending(memory_id) ON DELETE CASCADE,
            retry_at INTEGER NOT NULL,
            reason TEXT NOT NULL""",
        "block_link_pending" to """block_id TEXT NOT NULL UNIQUE REFERENCES block(record_key) ON DELETE CASCADE,
            historical INTEGER NOT NULL DEFAULT 0""",
        "journal_backoff" to """job TEXT NOT NULL UNIQUE,
            failures INTEGER NOT NULL,
            retry_at INTEGER NOT NULL""",
        "journal_batch_size" to """memory_id TEXT NOT NULL UNIQUE REFERENCES journal_pending(memory_id) ON DELETE CASCADE,
            size INTEGER NOT NULL""",
        "journal_skipped" to """memory_id TEXT NOT NULL UNIQUE REFERENCES ambient_memory(record_key) ON DELETE CASCADE""",
        "journal_aspect" to """block_id TEXT NOT NULL UNIQUE REFERENCES block(record_key) ON DELETE CASCADE,
            name TEXT NOT NULL,
            revision INTEGER NOT NULL""",
        "journal_fact" to """block_id TEXT NOT NULL REFERENCES block(record_key) ON DELETE CASCADE,
            at INTEGER NOT NULL,
            content TEXT NOT NULL,
            action TEXT NOT NULL,
            evidence TEXT NOT NULL""",
        "journal_carry" to """memory_id TEXT NOT NULL UNIQUE REFERENCES ambient_memory(record_key) ON DELETE CASCADE""",
        "journal_audio_wait" to """memory_id TEXT NOT NULL UNIQUE REFERENCES journal_pending(memory_id) ON DELETE CASCADE""",
        "journal_context_limit" to """memory_id TEXT NOT NULL UNIQUE REFERENCES journal_pending(memory_id) ON DELETE CASCADE,
            level INTEGER NOT NULL""",
        "token_usage" to """at INTEGER NOT NULL,
            category TEXT NOT NULL,
            input_tokens INTEGER,
            output_tokens INTEGER,
            cached_tokens INTEGER,
            total_tokens INTEGER""",
        "conversation_memory" to """text TEXT NOT NULL,
            revision INTEGER NOT NULL""",
        "journal_change" to """created_at INTEGER NOT NULL,
            label TEXT NOT NULL,
            scope TEXT NOT NULL,
            previous TEXT NOT NULL,
            applied TEXT NOT NULL,
            dangerous INTEGER NOT NULL,
            undone_at INTEGER""",
        "journal_vector" to """type TEXT NOT NULL,
            owner TEXT NOT NULL,
            version TEXT NOT NULL,
            embedding BLOB NOT NULL,
            UNIQUE(type, owner)""",
        "journal_category" to """record_key TEXT NOT NULL UNIQUE,
            name TEXT NOT NULL COLLATE NOCASE UNIQUE,
            description TEXT NOT NULL,
            icon TEXT NOT NULL,
            position INTEGER NOT NULL""",
        "block_category" to """block_id TEXT NOT NULL REFERENCES block(record_key) ON DELETE CASCADE,
            category_id TEXT NOT NULL REFERENCES journal_category(record_key) ON DELETE CASCADE,
            origin TEXT NOT NULL CHECK(origin IN ('agent','confirmed','excluded')),
            UNIQUE(block_id, category_id)""",
        "recording_session" to """record_key TEXT NOT NULL UNIQUE"""
    )

    private val indexes = listOf(
        "CREATE INDEX IF NOT EXISTS ambient_memory_time ON ambient_memory(started_at, record_key)",
        "CREATE INDEX IF NOT EXISTS speaker_name ON speaker_profile(name)",
        "CREATE INDEX IF NOT EXISTS ambient_memory_speaker_time ON ambient_memory(speaker_id,started_at,record_key)",
        "CREATE INDEX IF NOT EXISTS ambient_memory_session_time ON ambient_memory(session_id,started_at,record_key)",
        "CREATE INDEX IF NOT EXISTS memory_vector_version ON memory_vector(version, memory_id)",
        "CREATE INDEX IF NOT EXISTS block_time ON block(occurred_at,record_key)",
        "CREATE INDEX IF NOT EXISTS block_parent ON block(parent_id,occurred_at)",
        "CREATE INDEX IF NOT EXISTS block_kind ON block(kind,occurred_at,record_key)",
        "CREATE INDEX IF NOT EXISTS page_alias_page ON page_alias(page_id)",
        "CREATE INDEX IF NOT EXISTS block_backlinks ON block_reference(target,source)",
        "CREATE INDEX IF NOT EXISTS page_blocks ON block_page(page_id,block_id)",
        "CREATE INDEX IF NOT EXISTS source_blocks ON block_source(memory_id,block_id)",
        "CREATE INDEX IF NOT EXISTS journal_pending_time ON journal_pending(started_at,memory_id)",
        "CREATE INDEX IF NOT EXISTS checkpoint_time ON journal_checkpoint(created_at)",
        "CREATE INDEX IF NOT EXISTS journal_fact_time ON journal_fact(block_id,at,ID)",
        "CREATE INDEX IF NOT EXISTS token_usage_time ON token_usage(at)",
        "CREATE INDEX IF NOT EXISTS category_blocks ON block_category(category_id,block_id)"
    )

    private fun SQLiteDatabase.create(name: String, columns: String) {
        execSQL("CREATE TABLE $name(ID INTEGER PRIMARY KEY AUTOINCREMENT, $columns)")
    }

    fun create(db: SQLiteDatabase) = with(db) {
        for ((name,columns) in tables) create(name,columns)
        execSQL("INSERT INTO journal_category(record_key,name,description,icon,position) VALUES('items',?,?,'box',0)",
            arrayOf(appText(R.string.cat_items),appText(R.string.cat_items_description)))
        installIndexesAndTriggers()
        execSQL(entityDatesIndex)
        createChatEvents(db)
    }

    fun createChatEvents(db: SQLiteDatabase) = with(db) {
        execSQL("""CREATE TABLE IF NOT EXISTS journal_chat_event(
            ID INTEGER PRIMARY KEY AUTOINCREMENT,
            question_id INTEGER NOT NULL REFERENCES journal_chat(ID) ON DELETE CASCADE,
            kind TEXT NOT NULL, payload TEXT NOT NULL)""")
        execSQL("CREATE INDEX IF NOT EXISTS chat_event_turn ON journal_chat_event(question_id,ID)")
    }

    private const val entityDatesIndex = "CREATE INDEX IF NOT EXISTS page_created ON page(created_at,ID)"

    fun upgradeEntityDates(db: SQLiteDatabase) = with(db) {
        if ("created_at" !in columns("page")) execSQL("ALTER TABLE page ADD COLUMN created_at INTEGER")
        // Only an insertion in a saved transaction proves the original creation time.
        rawQuery("""SELECT previous,applied FROM journal_change WHERE undone_at IS NULL
            AND instr(applied,'"page":')>0 ORDER BY ID""",null).use { cursor ->
            while (cursor.moveToNext()) {
                try {
                    val before = JSONObject(cursor.getString(0)).optJSONArray("page") ?: continue
                    val after = JSONObject(cursor.getString(1)).optJSONArray("page") ?: continue
                    val known = (0 until before.length()).mapTo(hashSetOf()) { before.getJSONArray(it).getString(0) }
                    for (i in 0 until after.length()) {
                        val row = after.getJSONArray(i)
                        if (row.length() != 4 || row.getString(0) in known) continue
                        val created = row.getLong(3)
                        if (created > 0) execSQL("UPDATE page SET created_at=? WHERE record_key=? AND created_at IS NULL",
                            arrayOf<Any>(created,row.getString(0)))
                    }
                } catch (_: org.json.JSONException) {
                    // Incomplete legacy snapshots have no trustworthy date.
                }
            }
        }
        execSQL(entityDatesIndex)
    }

    private fun SQLiteDatabase.installIndexesAndTriggers() {
        indexes.forEach { execSQL(it) }
        createSummaryTriggers()
        createBlockLinkTriggers("record_key")
        createJournalVectorTriggers("record_key")
        execSQL("""CREATE TRIGGER journal_capture AFTER INSERT ON ambient_memory WHEN NEW.low_info=0 BEGIN
            INSERT INTO journal_pending(memory_id,started_at) VALUES(NEW.record_key,NEW.started_at);
        END""")
        execSQL("""CREATE TRIGGER clear_block_link_pending_backoff AFTER DELETE ON block_link_pending BEGIN
            DELETE FROM journal_backoff WHERE job='link/' || OLD.block_id;
        END""")
        for ((name,operation) in mapOf("new" to "INSERT","change" to "UPDATE OF session_id")) {
            execSQL("""CREATE TRIGGER session_number_$name AFTER $operation ON ambient_memory
                WHEN NOT EXISTS (SELECT 1 FROM recording_session WHERE record_key=NEW.session_id)
                BEGIN INSERT INTO recording_session(record_key) VALUES(NEW.session_id); END""")
        }
    }

    private fun SQLiteDatabase.columns(table: String) =
        rawQuery("PRAGMA table_info($table)",null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(1)) }
        }

    /** SQLiteOpenHelper owns this transaction. Backfill before enabling any side effects. */
    fun upgrade(db: SQLiteDatabase) = with(db) {
        check(inTransaction() && compileStatement("PRAGMA foreign_keys").use { it.simpleQueryForLong() == 0L })
        val sequences = if (columns("sqlite_sequence").isEmpty()) emptyMap() else rawQuery("SELECT name,seq FROM sqlite_sequence",null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0),c.getLong(1)) }
        }
        val triggers = rawQuery("SELECT name,tbl_name FROM sqlite_master WHERE type='trigger'",null).use { c ->
            buildList { while (c.moveToNext()) if (c.getString(1) in tables) add(c.getString(0)) }
        }
        for (trigger in triggers) execSQL("DROP TRIGGER \"${trigger.replace("\"","\"\"")}\"")
        for ((name,definition) in tables) {
            val old = columns(name)
            if ("ID" in old) continue
            if (old.isEmpty()) {
                create(name,definition)
                continue
            }
            val next = "new_$name"
            create(next,definition)
            val target = columns(next)
            val keys = old.associateWith {
                when (it) {
                    "seq" -> "ID"
                    "id" -> if ("record_key" in target) "record_key" else "ID"
                    else -> it
                }
            }.toMutableMap()
            check(target.containsAll(keys.values) && keys.size == keys.values.toSet().size)
            // Older vectors used WITHOUT ROWID. Calendar timestamps are not sequence numbers.
            if ("ID" !in keys.values && name !in setOf("journal_vector","journal_summary","journal_snapshot","journal_dirty"))
                keys["rowid"] = "ID"
            val order = if (name == "journal_vector") "type,owner" else "rowid"
            execSQL("""INSERT INTO $next(${keys.values.joinToString(",")})
                SELECT ${keys.keys.joinToString(",")} FROM $name ORDER BY $order""")
            check(compileStatement("SELECT (SELECT count(*) FROM $next)=(SELECT count(*) FROM $name)")
                .use { it.simpleQueryForLong() == 1L })
            execSQL("DROP TABLE $name")
            execSQL("ALTER TABLE $next RENAME TO $name")
            // Deleting the highest record must not make its number available after upgrade.
            sequences[name]?.let { high ->
                execSQL("""INSERT INTO sqlite_sequence(name,seq)
                    SELECT ?,? WHERE NOT EXISTS (SELECT 1 FROM sqlite_sequence WHERE name=?)""",
                    arrayOf<Any>(name,high,name))
                execSQL("UPDATE sqlite_sequence SET seq=max(seq,?) WHERE name=?",arrayOf<Any>(high,name))
            }
        }
        execSQL("""INSERT INTO recording_session(record_key)
            SELECT session_id FROM ambient_memory WHERE NOT EXISTS
            (SELECT 1 FROM recording_session WHERE record_key=session_id) GROUP BY session_id ORDER BY min(ID)""")
        installIndexesAndTriggers()
        check(rawQuery("PRAGMA foreign_key_check",null).use { !it.moveToFirst() })
    }
}
