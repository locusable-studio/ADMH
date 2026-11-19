package com.locusable.admh.speaker

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import java.util.UUID
import org.json.JSONObject

internal fun SQLiteDatabase.createSpeakerTables() {
    execSQL("CREATE TABLE speaker_profile(id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL, embedding TEXT NOT NULL, model_version TEXT NOT NULL, is_self INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)")
    execSQL("CREATE INDEX speaker_name ON speaker_profile(name)")
    execSQL("ALTER TABLE ambient_memory ADD COLUMN speaker_id TEXT REFERENCES speaker_profile(id) ON DELETE SET NULL")
    execSQL("ALTER TABLE ambient_memory ADD COLUMN speaker_status TEXT NOT NULL DEFAULT 'disabled'")
    execSQL("ALTER TABLE ambient_memory ADD COLUMN speaker_score REAL NOT NULL DEFAULT 0")
    execSQL("CREATE INDEX ambient_memory_speaker_time ON ambient_memory(speaker_id,started_at,id)")
    execSQL("CREATE INDEX ambient_memory_session_time ON ambient_memory(session_id,started_at,id)")
}

internal data class SpeakerProfile(val id: String, val name: String, val embedding: FloatArray, val isSelf: Boolean, val createdAt: Long)
internal data class SpeakerMatch(
    val id: String? = null,
    val status: String = "disabled",
    val score: Float = 0f,
    val isSelf: Boolean = false,
) {
    fun json() = JSONObject().put("id", id ?: JSONObject.NULL).put("status", status).put("score", score)
    companion object {
        fun from(json: JSONObject?) = if (json == null) SpeakerMatch() else SpeakerMatch(
            json.optString("id").takeUnless { it.isBlank() || it == "null" }, json.optString("status", "disabled"), json.optDouble("score", 0.0).toFloat())
    }
}

internal object SpeakerStore {
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private data class Stored(val id: String, val name: String, val encoded: String, val self: Boolean, val createdAt: Long)
    private data class Cached(val path: String, val revision: Long, val profiles: List<SpeakerProfile>)
    @Volatile private var cached: Cached? = null
    private fun stored(db: SQLiteDatabase): List<Stored> = db.rawQuery(
        "SELECT id,name,embedding,is_self,created_at FROM speaker_profile WHERE model_version=? ORDER BY created_at,id",
        arrayOf(SpeakerModelStore.VERSION)).use { c -> buildList {
        while (c.moveToNext()) add(Stored(c.getString(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getLong(4)))
    } }
    suspend fun list(context: Context): List<SpeakerProfile> {
        val revision = changes.value
        val path = context.filesDir.absolutePath
        cached?.takeIf { it.path == path && it.revision == revision }?.let { return it.profiles }
        val records = SessionStore.locked(context) { stored(it) }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            records.map { SpeakerProfile(it.id, it.name, SpeakerCipher.decrypt(it.id, it.encoded), it.self, it.createdAt) }
        }.also { cached = Cached(path, revision, it) }
    }
    suspend fun currentSelf(context: Context): SpeakerProfile? = list(context).lastOrNull { it.isSelf }

    suspend fun saveSelf(context: Context, name: String, embedding: FloatArray): String =
        save(context, null, name, embedding, self = true, replaceSelf = true)

    suspend fun save(context: Context, id: String?, name: String, embedding: FloatArray?, self: Boolean): String =
        save(context, id, name, embedding, self, replaceSelf = false)

    private suspend fun save(
        context: Context, id: String?, name: String, embedding: FloatArray?, self: Boolean, replaceSelf: Boolean,
    ): String {
        require(name.trim().isNotEmpty() && name.trim().length <= 40)
        embedding?.let { require(SpeakerMath.normalize(it) != null) }
        val result = SessionStore.locked(context) { db -> db.inTransaction {
            val existingId = if (replaceSelf) rawQuery(
                "SELECT id FROM speaker_profile WHERE model_version=? AND is_self=1 ORDER BY created_at DESC,id DESC LIMIT 1",
                arrayOf(SpeakerModelStore.VERSION),
            ).use { if (it.moveToFirst()) it.getString(0) else null } else id
            val key = existingId ?: UUID.randomUUID().toString()
            if (existingId == null) {
                require(embedding != null)
                execSQL("INSERT INTO speaker_profile(id,name,embedding,model_version,is_self,created_at) VALUES(?,?,?,?,?,?)", arrayOf(key,name.trim(),SpeakerCipher.encrypt(key,embedding),SpeakerModelStore.VERSION,if(self) 1 else 0,System.currentTimeMillis()))
            } else {
                check(rawQuery("SELECT 1 FROM speaker_profile WHERE id=?", arrayOf(existingId)).use { it.moveToFirst() })
                execSQL("UPDATE speaker_profile SET name=?,is_self=? WHERE id=?", arrayOf(name.trim(),if(self) 1 else 0,existingId))
                if (embedding != null) execSQL("UPDATE speaker_profile SET embedding=?,model_version=?,created_at=? WHERE id=?", arrayOf(SpeakerCipher.encrypt(existingId,embedding),SpeakerModelStore.VERSION,System.currentTimeMillis(),existingId))
            }
            key
        } }
        changes.value++
        MemoryStore.changes.value++
        return result
    }
    suspend fun deleteSelf(context: Context) {
        SessionStore.locked(context) { db -> db.inTransaction {
            execSQL("UPDATE ambient_memory SET speaker_id=NULL,speaker_status='unidentified',speaker_score=0 WHERE speaker_id IN (SELECT id FROM speaker_profile WHERE is_self=1)")
            execSQL("DELETE FROM speaker_profile WHERE is_self=1")
        } }
        changes.value++
        MemoryStore.changes.value++
    }
    suspend fun delete(context: Context, id: String) {
        SessionStore.locked(context) { db -> db.inTransaction {
            execSQL("UPDATE ambient_memory SET speaker_id=NULL,speaker_status='unidentified',speaker_score=0 WHERE speaker_id=?", arrayOf(id))
            execSQL("DELETE FROM speaker_profile WHERE id=?", arrayOf(id))
        } }
        changes.value++
        MemoryStore.changes.value++
    }
}
