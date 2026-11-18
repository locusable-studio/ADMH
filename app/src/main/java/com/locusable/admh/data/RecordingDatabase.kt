package com.locusable.admh.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.locusable.admh.data.memory.createDailyMemorySummaries
import com.locusable.admh.data.memory.createMemoryProcessingQueue
import com.locusable.admh.data.memory.createMemoryTables
import com.locusable.admh.data.memory.createMemoryTopics
import com.locusable.admh.data.memory.createMemoryVectors
import com.locusable.admh.data.memory.createStandaloneMemories
import com.locusable.admh.data.session.createConversationVectors
import com.locusable.admh.data.session.createSessionTables
import com.locusable.admh.data.session.createTaskSessions
import com.locusable.admh.speaker.allowDuplicateSpeakerNames
import com.locusable.admh.speaker.createSpeakerTables
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The recording store serializes access. Only one database handle is needed per app process. */
internal class RecordingDatabase private constructor(context: Context, path: String) :
    SQLiteOpenHelper(context, path, null, 18) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE recording (
                id TEXT PRIMARY KEY NOT NULL,
                audio TEXT,
                conversationAudio TEXT,
                createdAt INTEGER,
                durationMillis INTEGER,
                schemaVersion INTEGER,
                intakeVersion INTEGER,
                $fields
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE card (
                id TEXT PRIMARY KEY NOT NULL,
                source_id TEXT NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
                position INTEGER NOT NULL,
                $fields
            )
        """.trimIndent())
        db.execSQL("CREATE UNIQUE INDEX card_source_position ON card(source_id, position)")
        db.execSQL("""
            CREATE TABLE conversation_turn (
                source_id TEXT NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
                position INTEGER NOT NULL,
                id TEXT,
                text TEXT NOT NULL,
                at INTEGER NOT NULL,
                replyTo TEXT NOT NULL DEFAULT '',
                PRIMARY KEY(source_id, position)
            )
        """.trimIndent())
        db.execSQL("CREATE TABLE migration (name TEXT PRIMARY KEY NOT NULL)")
        db.execSQL("CREATE TABLE index_version (id INTEGER PRIMARY KEY, version TEXT NOT NULL, complete INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE index_dirty (source_id TEXT PRIMARY KEY NOT NULL)")
        db.execSQL("""
            CREATE TABLE indexed_card (
                id TEXT PRIMARY KEY NOT NULL,
                source_id TEXT NOT NULL REFERENCES recording(id) ON DELETE CASCADE,
                text TEXT NOT NULL, category TEXT NOT NULL, created_at INTEGER NOT NULL,
                fingerprint TEXT NOT NULL, vector_ready INTEGER NOT NULL, archived INTEGER NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX indexed_card_source ON indexed_card(source_id)")
        db.execSQL("CREATE INDEX indexed_card_pending ON indexed_card(id) WHERE vector_ready = 0")
        db.execSQL("""
            CREATE TABLE indexed_term (
                card_id TEXT NOT NULL REFERENCES indexed_card(id) ON DELETE CASCADE,
                term TEXT NOT NULL,
                PRIMARY KEY(card_id, term)
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX indexed_term_lookup ON indexed_term(term, card_id)")
        db.createRecordingDetails()
        db.createSessionTables()
        db.createTaskSessions()
        db.createConversationVectors()
        db.createMemoryTables()
        db.createMemoryTopics()
        db.createStandaloneMemories()
        db.createMemoryProcessingQueue()
        db.createDailyMemorySummaries()
        db.createMemoryVectors()
        db.createSpeakerTables()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 18) db.createTaskSessions()
        if (oldVersion in 8..16) db.allowDuplicateSpeakerNames()
        if (oldVersion < 12) db.createStandaloneMemories()
        if (oldVersion < 5) db.createMemoryTables()
        if (oldVersion < 7) db.createMemoryVectors()
        if (oldVersion < 8) db.createSpeakerTables()
        if (oldVersion < 9) db.createMemoryTopics()
        if (oldVersion in 9..15) db.execSQL("ALTER TABLE memory_topic ADD COLUMN provisional_title TEXT NOT NULL DEFAULT ''")
        if (oldVersion in 9..12) db.execSQL("ALTER TABLE memory_topic ADD COLUMN is_other INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 10) {
            if (oldVersion >= 9) {
                db.execSQL("ALTER TABLE memory_topic ADD COLUMN closed INTEGER NOT NULL DEFAULT 1")
                db.execSQL("UPDATE memory_topic SET closed=0,title='',summary='' WHERE id=(SELECT id FROM memory_topic ORDER BY started_at DESC,id DESC LIMIT 1)")
            }
            db.createMemoryProcessingQueue()
        }
        if (oldVersion < 11) {
            if (oldVersion >= 10) {
                db.execSQL("ALTER TABLE memory_processing_queue RENAME TO memory_processing_queue_old")
                db.execSQL("DROP INDEX memory_processing_pending")
                db.execSQL("CREATE TABLE memory_processing_queue (id INTEGER PRIMARY KEY AUTOINCREMENT, slot INTEGER NOT NULL UNIQUE, cutoff INTEGER NOT NULL, stage TEXT NOT NULL DEFAULT 'partition' CHECK(stage IN ('partition','titles','cards','daily','done')))")
                db.execSQL("INSERT INTO memory_processing_queue(id,slot,cutoff,stage) SELECT id,slot,cutoff,stage FROM memory_processing_queue_old")
                db.execSQL("DROP TABLE memory_processing_queue_old")
                db.execSQL("CREATE INDEX memory_processing_pending ON memory_processing_queue(id) WHERE stage!='done'")
            }
            db.createDailyMemorySummaries()
        }
        if (oldVersion < 4) db.createSessionTables()
        if (oldVersion < 14) db.createConversationVectors()
        if (oldVersion < 15) {
            val now = System.currentTimeMillis()
            db.execSQL("DELETE FROM memory_topic_draft")
            db.execSQL("DELETE FROM memory_topic_source")
            db.execSQL("DELETE FROM memory_topic")
            val pending = db.rawQuery("SELECT id FROM memory_processing_queue WHERE stage!='done' ORDER BY id LIMIT 1", null).use {
                if (it.moveToFirst()) it.getLong(0) else null
            }
            if (pending != null) db.execSQL("UPDATE memory_processing_queue SET stage='partition',cutoff=MAX(cutoff,?) WHERE id=?", arrayOf(now, pending))
            else db.execSQL("INSERT INTO memory_processing_queue(slot,cutoff,stage) VALUES (?,?,'partition') ON CONFLICT(slot) DO UPDATE SET cutoff=excluded.cutoff,stage='partition'",
                arrayOf(now / (15 * 60_000L), now))
        }
        if (oldVersion < 3) db.execSQL("ALTER TABLE conversation_turn ADD COLUMN replyTo TEXT NOT NULL DEFAULT ''")
        if (oldVersion < 2) {
            db.createRecordingDetails()
            db.rawQuery("SELECT id FROM recording", null).use { ids ->
                while (ids.moveToNext()) {
                    val id = ids.getString(0)
                    read(db, id)?.let { db.saveRecording(id, it) }
                }
            }
        }
        if (oldVersion < 6) {
            val ids = db.rawQuery("SELECT id FROM recording", null).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
            fun restoreCard(card: JSONObject) {
                if (card.optBoolean("archived")) {
                    card.put("archived", false).put("reminderAt", 0)
                    if (card.optString("reminderState") != "completed") card.put("reminderState", "none")
                    card.optJSONArray("items")?.let { items -> repeat(items.length()) { items.getJSONObject(it).put("archived", false) } }
                }
            }
            ids.forEach { id -> read(db, id)?.let { root ->
                if (!root.optBoolean("conversationOnly") && root.optString("harnessSessionId").isBlank() && root.optString("aiState") == "ready" && !root.optBoolean("manualOperation")) restoreCard(root)
                root.optJSONArray("cards")?.let { cards ->
                    repeat(cards.length()) { restoreCard(cards.getJSONObject(it)) }
                }
                db.saveRecording(id, root)
            } }
            db.execSQL("INSERT OR IGNORE INTO index_dirty(source_id) SELECT id FROM recording")
        }
    }

    fun sourceIds(): List<String> = readableDatabase.rawQuery(
        "SELECT id FROM recording ORDER BY id DESC", null
    ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }

    fun read(id: String): JSONObject? = read(readableDatabase, id)

    private fun read(db: SQLiteDatabase, id: String): JSONObject? {
        val root = db.query("recording", null, "id = ?", arrayOf(id), null, null, null).use {
            if (it.moveToFirst()) it.metadata() else null
        } ?: return null
        val cards = JSONArray()
        db.query("card", null, "source_id = ?", arrayOf(id), null, null, "position").use {
            while (it.moveToNext()) cards.put(it.metadata())
        }
        if (cards.length() > 0) root.put("cards", cards)
        val turns = JSONArray()
        db.query("conversation_turn", arrayOf("id", "text", "at", "replyTo"), "source_id = ?", arrayOf(id),
            null, null, "position").use {
            while (it.moveToNext()) {
                val turn = JSONObject().put("text", it.getString(1)).put("at", it.getLong(2)).put("replyTo", it.getString(3))
                if (!it.isNull(0)) turn.put("id", it.getString(0))
                turns.put(turn)
            }
        }
        if (turns.length() > 0) root.put("conversationTurns", turns)
        db.readRecordingDetails(id, root)
        return root
    }

    fun saveAll(records: Map<String, JSONObject>) = writableDatabase.inTransaction {
        records.forEach { (id, root) -> saveRecording(id, root) }
    }

    fun save(id: String, root: JSONObject) = writableDatabase.inTransaction {
        saveRecording(id, root)
    }

    fun saveConversationCheckpoint(id: String, root: JSONObject) {
        writableDatabase.update("recording", ContentValues().apply {
            put("details", root.values(sourceFields).getAsString("details"))
        }, "id = ? AND revision = ?", arrayOf(id, root.getInt("revision").toString()))
    }

    private fun SQLiteDatabase.saveRecording(id: String, root: JSONObject) {
        val record = root.values(sourceFields).apply { put("id", id) }
        if (update("recording", record, "id = ?", arrayOf(id)) == 0) {
            insertOrThrow("recording", null, record)
        }
        delete("card", "source_id = ?", arrayOf(id))
        root.optJSONArray("cards")?.let { cards ->
            for (position in 0 until cards.length()) {
                val card = cards.getJSONObject(position)
                insertOrThrow("card", null, card.values(cardFields).apply {
                    put("id", card.getString("id"))
                    put("source_id", id)
                    put("position", position)
                })
            }
        }
        delete("conversation_turn", "source_id = ?", arrayOf(id))
        root.optJSONArray("conversationTurns")?.let { turns ->
            for (position in 0 until turns.length()) {
                val turn = turns.getJSONObject(position)
                insertOrThrow("conversation_turn", null, ContentValues().apply {
                    put("source_id", id)
                    put("position", position)
                    if (!turn.isNull("id")) put("id", turn.getString("id"))
                    put("text", turn.getString("text"))
                    put("at", turn.getLong("at"))
                    put("replyTo", turn.optString("replyTo"))
                })
            }
        }
        saveRecordingDetails(id, root)
        markIndexDirty(id)
    }

    fun delete(id: String) = writableDatabase.inTransaction {
        delete("recording", "id = ?", arrayOf(id))
        delete("index_dirty", "source_id = ?", arrayOf(id))
    }

    fun dirtyVector(sourceId: String) = writableDatabase.markIndexDirty(sourceId)

    private fun SQLiteDatabase.markIndexDirty(sourceId: String) {
        execSQL("INSERT OR IGNORE INTO index_dirty(source_id) VALUES (?)", arrayOf(sourceId))
    }

    private var legacyImported = false

    fun importLegacy(ids: () -> List<String>, read: (String) -> JSONObject?, progress: (Int, Int) -> Unit) {
        if (legacyImported) return
        val db = writableDatabase
        val done = db.rawQuery("SELECT 1 FROM migration WHERE name = 'legacy_recordings'", null)
            .use { it.moveToFirst() }
        if (done) {
            legacyImported = true
            return
        }
        val sources = ids()
        if (sources.isNotEmpty()) progress(0, sources.size)
        var processed = 0
        var unreadable = false
        for (batch in sources.chunked(64)) {
            db.inTransaction {
                for (id in batch) {
                    val exists = rawQuery("SELECT 1 FROM recording WHERE id = ?", arrayOf(id)).use { it.moveToFirst() }
                    if (!exists) {
                        val legacy = try {
                            read(id)
                        } catch (_: org.json.JSONException) {
                            unreadable = true
                            null
                        } catch (_: java.io.IOException) {
                            unreadable = true
                            null
                        }
                        if (legacy != null) saveRecording(id, legacy)
                    }
                }
            }
            processed += batch.size
            progress(processed, sources.size)
        }
        if (unreadable) {
            android.util.Log.w("CuipMigration", "Unreadable legacy metadata retained for another import attempt")
        } else {
            db.execSQL("INSERT OR IGNORE INTO migration(name) VALUES ('legacy_recordings')")
        }
        legacyImported = true
    }

    private fun JSONObject.values(columns: Set<String>): ContentValues = ContentValues().apply {
        val extra = JSONObject()
        for (key in columns) {
            when (val value = opt(key)) {
                null, JSONObject.NULL -> putNull(key)
                is Boolean -> put(key, if (value) 1 else 0)
                is Number -> put(key, value.toLong())
                else -> put(key, value.toString())
            }
        }
        this@values.keys().forEach { key ->
            if (key !in columns && key !in relationalKeys) extra.put(key, this@values.get(key))
        }
        put("details", extra.toString())
    }

    private fun Cursor.metadata(): JSONObject = JSONObject(getString(getColumnIndexOrThrow("details"))).also { result ->
        columnNames.forEachIndexed { index, key ->
            if (key !in internalColumns && !isNull(index)) {
                when {
                    key in booleanFields -> result.put(key, getInt(index) != 0)
                    getType(index) == Cursor.FIELD_TYPE_INTEGER -> result.put(key, getLong(index))
                    else -> result.put(key, getString(index))
                }
            }
        }
    }

    companion object {
        private val booleanFields = setOf("archived", "automaticColor", "vectorEligible", "deleted")
        private val cardFields = setOf("text", "category", "aiState", "aiError", "reminderText", "reminderAt",
            "reminderState", "revision", "zoneId", "colorIndex") + booleanFields
        private val sourceFields = cardFields + setOf("audio", "conversationAudio", "createdAt", "durationMillis",
            "schemaVersion", "intakeVersion")
        private val relationalKeys = setOf("id", "cards", "conversationTurns") + recordingDetailKeys
        private val internalColumns = setOf("details", "source_id", "position")
        private val fields = """
            text TEXT, category TEXT, aiState TEXT, aiError TEXT,
            reminderText TEXT, reminderAt INTEGER, reminderState TEXT, revision INTEGER, zoneId TEXT,
            colorIndex INTEGER, archived INTEGER, automaticColor INTEGER, vectorEligible INTEGER,
            deleted INTEGER, details TEXT NOT NULL
        """.trimIndent()
        private val databases = java.util.concurrent.ConcurrentHashMap<String, RecordingDatabase>()

        fun get(context: Context): RecordingDatabase {
            val path = File(AppStorage.directory(context, "memory"), "admh.db").absolutePath
            return databases.computeIfAbsent(path) {
                RecordingDatabase(context.applicationContext, path).apply { setWriteAheadLoggingEnabled(true) }
            }
        }
    }
}

internal inline fun <T> SQLiteDatabase.inTransaction(block: SQLiteDatabase.() -> T): T {
    beginTransaction()
    return try {
        block().also { setTransactionSuccessful() }
    } finally {
        endTransaction()
    }
}
