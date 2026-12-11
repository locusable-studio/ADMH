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
import com.locusable.admh.data.memory.createDeferredTopicTail
import com.locusable.admh.data.memory.createMemoryVectors
import com.locusable.admh.data.memory.createStandaloneMemories
import com.locusable.admh.data.session.createConversationMemory
import com.locusable.admh.data.session.createConversationVectors
import com.locusable.admh.data.session.createReusableReadIndex
import com.locusable.admh.data.session.createSessionTables
import com.locusable.admh.data.session.createTaskSessions
import com.locusable.admh.data.session.detachCardChangeHistory
import com.locusable.admh.data.session.indexModelJournal
import com.locusable.admh.speaker.createSpeakerTables
import com.locusable.admh.speaker.addSpeakerCoverageColumn
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** The recording store serializes access. Only one database handle is needed per app process. */
internal class RecordingDatabase private constructor(context: Context, path: String) :
    SQLiteOpenHelper(context, path, null, VERSION) {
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
                clarification_answer TEXT,
                PRIMARY KEY(source_id, position)
            )
        """.trimIndent())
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
        db.createConversationMemory()
        db.createMemoryTables()
        db.createMemoryTopics()
        db.createDeferredTopicTail()
        com.locusable.admh.data.memory.TopicVectors.createTable(db)
        createTopicSearchGeneration(db)
        db.createStandaloneMemories()
        db.createMemoryProcessingQueue()
        db.createDailyMemorySummaries()
        db.createMemoryVectors()
        db.createSpeakerTables()
        db.createTokenUsageTables()
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 21 until VERSION && newVersion == VERSION) { "数据库版本不匹配：$oldVersion，当前版本：$newVersion" }
        if (oldVersion == 21) {
            check(db.rawQuery("SELECT clarification_answer FROM conversation_turn LIMIT 0", null).use { it.columnCount == 1 })
        }
        if (oldVersion < 23) db.createTokenUsageTables()
        if (oldVersion < 24) db.createDeferredTopicTail()
        if (oldVersion < 26) db.addSpeakerCoverageColumn()
        if (oldVersion < 27) recoverUnansweredExtractions(db)
        if (oldVersion < 28) {
            db.execSQL("ALTER TABLE memory_processing_queue ADD COLUMN last_error TEXT NOT NULL DEFAULT ''")
            db.execSQL("UPDATE memory_day_summary SET state='pending' WHERE state='failed'")
            db.execSQL("UPDATE memory_summary SET completed_at=NULL WHERE completed_at IS NOT NULL AND error!=''")
        }
        if (oldVersion < 29) {
            db.execSQL("ALTER TABLE harness_call ADD COLUMN decision_position INTEGER")
            db.execSQL("ALTER TABLE harness_call ADD COLUMN reuse_key TEXT")
            db.createReusableReadIndex()
            createTopicSearchGeneration(db)
        }
        if (oldVersion < 30) {
            db.execSQL("ALTER TABLE memory_topic_draft ADD COLUMN progress TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("DELETE FROM memory_topic_draft")
        }
        if (oldVersion < 31) {
            db.execSQL("ALTER TABLE memory_topic ADD COLUMN summary_origin TEXT NOT NULL DEFAULT ''")
            db.execSQL("DELETE FROM memory_topic_draft")
            db.execSQL("""UPDATE memory_day_summary SET cursor_at=-1,cursor_id='',draft=NULL,
                revision=revision+1,error='' WHERE state='pending' AND draft IS NOT NULL""")
        }
        if (oldVersion < 32) {
            db.createConversationMemory()
            db.detachCardChangeHistory()
        }
        db.indexModelJournal()
    }

    private fun createTopicSearchGeneration(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE topic_search_generation (generation INTEGER NOT NULL)")
        db.execSQL("INSERT INTO topic_search_generation VALUES (0)")
        for (table in listOf("memory_topic", "memory_topic_source", "ambient_memory", "topic_vector")) {
            for (operation in listOf("INSERT", "UPDATE", "DELETE")) {
                db.execSQL("""
                    CREATE TRIGGER ${table}_search_generation_$operation AFTER $operation ON $table
                    BEGIN UPDATE topic_search_generation SET generation=generation+1; END
                """.trimIndent())
            }
        }
    }

    private fun recoverUnansweredExtractions(db: SQLiteDatabase) {
        val batchIds = db.rawQuery(
            "SELECT id FROM memory_summary WHERE completed_at IS NOT NULL AND error=?",
            arrayOf("已达到每批 3 次模型请求上限")
        ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }
        for (batchId in batchIds) {
            val checkpoint = java.util.UUID.nameUUIDFromBytes("cards:$batchId".toByteArray(Charsets.UTF_8)).toString()
            // Keep user inputs. Only reopen batches whose journal contains no model response or tool action.
            val changed = db.compileStatement("""
                UPDATE agent_task_session SET history=(
                    SELECT json_group_array(json(value)) FROM json_each(history)
                    WHERE json_type(value,'$.model_request_attempt') IS NULL
                ) WHERE id=? AND receipt IS NULL
                AND (SELECT count(*) FROM json_each(history) WHERE json_type(value,'$.model_request_attempt')='integer')=3
                AND NOT EXISTS (SELECT 1 FROM json_each(history)
                    WHERE json_type(value,'$.model_request_attempt') IS NULL
                    AND coalesce(json_extract(value,'$.role'),'') != 'user')
            """.trimIndent()).use { statement ->
                statement.bindString(1, checkpoint)
                statement.executeUpdateDelete()
            }
            if (changed == 1) db.execSQL("UPDATE memory_summary SET error='', completed_at=NULL WHERE id=?", arrayOf(batchId))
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
        db.query("conversation_turn", arrayOf("id", "text", "at", "replyTo", "clarification_answer"), "source_id = ?", arrayOf(id),
            null, null, "position").use {
            while (it.moveToNext()) {
                val turn = JSONObject().put("text", it.getString(1)).put("at", it.getLong(2)).put("replyTo", it.getString(3))
                if (!it.isNull(0)) turn.put("id", it.getString(0))
                if (!it.isNull(4)) turn.put("clarificationAnswer", JSONObject(it.getString(4)))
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
                    turn.optJSONObject("clarificationAnswer")?.let { put("clarification_answer", it.toString()) }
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
        const val VERSION = 33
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
