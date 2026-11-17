package com.locusable.admh.speaker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.harness.HarnessStore
import com.locusable.admh.data.inTransaction
import org.json.JSONObject
import java.util.UUID

internal fun SQLiteDatabase.createSpeakerTables() {
    execSQL("CREATE TABLE speaker_profile(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, embedding TEXT NOT NULL, model_version TEXT NOT NULL, is_self INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)")
    execSQL("CREATE INDEX speaker_name ON speaker_profile(name)")
    execSQL("CREATE UNIQUE INDEX speaker_self ON speaker_profile(is_self) WHERE is_self=1")
    execSQL("ALTER TABLE ambient_memory ADD COLUMN speaker_id TEXT REFERENCES speaker_profile(id) ON DELETE SET NULL")
    execSQL("ALTER TABLE ambient_memory ADD COLUMN speaker_status TEXT NOT NULL DEFAULT 'disabled'")
    execSQL("ALTER TABLE ambient_memory ADD COLUMN speaker_score REAL NOT NULL DEFAULT 0")
    execSQL("CREATE INDEX ambient_memory_speaker_time ON ambient_memory(speaker_id,started_at,id)")
    execSQL("CREATE INDEX ambient_memory_session_time ON ambient_memory(session_id,started_at,id)")
}

internal fun SQLiteDatabase.allowDuplicateSpeakerNames() {
    execSQL("CREATE TEMP TABLE speaker_links_backup AS SELECT id,speaker_id FROM ambient_memory WHERE speaker_id IS NOT NULL")
    execSQL("CREATE TABLE speaker_profile_new(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, embedding TEXT NOT NULL, model_version TEXT NOT NULL, is_self INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)")
    execSQL("INSERT INTO speaker_profile_new SELECT id,name,embedding,model_version,is_self,created_at FROM speaker_profile")
    execSQL("DROP TABLE speaker_profile")
    execSQL("ALTER TABLE speaker_profile_new RENAME TO speaker_profile")
    execSQL("CREATE UNIQUE INDEX speaker_self ON speaker_profile(is_self) WHERE is_self=1")
    execSQL("CREATE INDEX speaker_name ON speaker_profile(name)")
    execSQL("UPDATE ambient_memory SET speaker_id=(SELECT speaker_id FROM speaker_links_backup WHERE speaker_links_backup.id=ambient_memory.id) WHERE id IN (SELECT id FROM speaker_links_backup)")
    execSQL("DROP TABLE speaker_links_backup")
    rawQuery("PRAGMA foreign_key_check", null).use { check(!it.moveToFirst()) }
}

internal data class SpeakerProfile(val id: String, val name: String, val embedding: FloatArray, val isSelf: Boolean, val createdAt: Long)
internal data class SpeakerMatch(val id: String? = null, val status: String = "disabled", val score: Float = 0f) {
    fun json() = JSONObject().put("id", id ?: JSONObject.NULL).put("status", status).put("score", score)
    companion object {
        fun from(json: JSONObject?) = if (json == null) SpeakerMatch() else SpeakerMatch(
            json.optString("id").takeUnless { it.isBlank() || it == "null" }, json.optString("status", "disabled"), json.optDouble("score", 0.0).toFloat())
    }
}

internal object SpeakerStore {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    fun list(db: SQLiteDatabase): List<SpeakerProfile> = db.rawQuery("SELECT id,name,embedding,is_self,created_at FROM speaker_profile WHERE model_version=? ORDER BY created_at,id", arrayOf(SpeakerModelStore.VERSION)).use { c ->
        buildList { while (c.moveToNext()) {
            val v = SpeakerCipher.decrypt(c.getString(0),c.getString(2))
            add(SpeakerProfile(c.getString(0), c.getString(1), v, c.getInt(3) == 1, c.getLong(4)))
        } }
    }
    suspend fun list(context: Context) = HarnessStore.locked(context) { list(it) }
    suspend fun save(context: Context, id: String?, name: String, embedding: FloatArray?, self: Boolean): String {
        require(name.trim().isNotEmpty() && name.trim().length <= 40)
        embedding?.let { require(SpeakerMath.normalize(it) != null) }
        val result = HarnessStore.locked(context) { db -> db.inTransaction {
            val key = id ?: UUID.randomUUID().toString()
            if (self) execSQL("UPDATE speaker_profile SET is_self=0 WHERE is_self=1")
            if (id == null) {
                require(embedding != null)
                execSQL("INSERT INTO speaker_profile(id,name,embedding,model_version,is_self,created_at) VALUES(?,?,?,?,?,?)", arrayOf(key,name.trim(),SpeakerCipher.encrypt(key,embedding),SpeakerModelStore.VERSION,if(self) 1 else 0,System.currentTimeMillis()))
            } else {
                check(rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(id)).use { it.moveToFirst() })
                execSQL("UPDATE speaker_profile SET name=?,is_self=? WHERE id=?", arrayOf(name.trim(),if(self) 1 else 0,id))
                if (embedding != null) execSQL("UPDATE speaker_profile SET embedding=?,model_version=?,created_at=? WHERE id=?", arrayOf(SpeakerCipher.encrypt(id,embedding),SpeakerModelStore.VERSION,System.currentTimeMillis(),id))
            }
            key
        } }
        changes.value++
        MemoryStore.changes.value++
        return result
    }
    suspend fun delete(context: Context, id: String) {
        HarnessStore.locked(context) { db -> db.inTransaction {
            execSQL("UPDATE ambient_memory SET speaker_id=NULL,speaker_status='unidentified',speaker_score=0 WHERE speaker_id=?", arrayOf(id))
            execSQL("DELETE FROM speaker_profile WHERE id=?", arrayOf(id))
        } }
        changes.value++
        MemoryStore.changes.value++
    }
}
