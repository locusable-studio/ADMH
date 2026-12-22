package com.locusable.admh.speaker

import android.content.Context
import com.locusable.admh.data.inTransaction
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.session.SessionStore
import org.json.JSONObject

internal data class SpeakerProfile(val id: String, val name: String, val embedding: FloatArray, val isSelf: Boolean, val createdAt: Long)
internal data class SpeakerMatch(
    val id: String? = null,
    val status: String = "disabled",
    val score: Float = 0f,
    val isSelf: Boolean = false,
    val selfCoverage: Float? = null,
) {
    fun json() = JSONObject().put("id", id ?: JSONObject.NULL).put("status", status).put("score", score)
        .put("self_coverage", selfCoverage)
    companion object {
        fun from(json: JSONObject?) = if (json == null) SpeakerMatch() else SpeakerMatch(
            json.optString("id").takeUnless { it.isBlank() || it == "null" }, json.optString("status", "disabled"),
            json.optDouble("score", 0.0).toFloat(),
            selfCoverage = json.optDouble("self_coverage").takeIf { it.isFinite() }?.toFloat(),
        )
    }
}

internal object SpeakerStore {
    const val SELF_ID = "my-voiceprint"
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private data class Cached(val path: String, val revision: Long, val profile: SpeakerProfile?)
    @Volatile private var cached: Cached? = null
    suspend fun currentSelf(context: Context): SpeakerProfile? {
        val revision = changes.value
        val path = context.filesDir.absolutePath
        cached?.takeIf { it.path == path && it.revision == revision }?.let { return it.profile }
        val record = SessionStore.locked(context) { db ->
            db.rawQuery(
                "SELECT name,embedding,created_at FROM speaker_profile WHERE record_key=? AND model_version=?",
                arrayOf(SELF_ID, SpeakerModelStore.VERSION),
            ).use { c ->
                if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getLong(2)) else null
            }
        }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            record?.let { (name, encoded, createdAt) ->
                SpeakerProfile(SELF_ID, name, SpeakerCipher.decrypt(SELF_ID, encoded), true, createdAt)
            }
        }.also { cached = Cached(path, revision, it) }
    }

    suspend fun saveSelf(context: Context, name: String, embedding: FloatArray): String {
        require(SpeakerMath.normalize(embedding) != null)
        SessionStore.locked(context) { db ->
            db.execSQL(
                """INSERT INTO speaker_profile(record_key,name,embedding,model_version,is_self,created_at) VALUES(?,?,?,?,1,?)
                   ON CONFLICT(record_key) DO UPDATE SET name=excluded.name,embedding=excluded.embedding,
                   model_version=excluded.model_version,is_self=1,created_at=excluded.created_at""",
                arrayOf<Any>(SELF_ID, name, SpeakerCipher.encrypt(SELF_ID, embedding), SpeakerModelStore.VERSION, System.currentTimeMillis()),
            )
        }
        changes.value++
        MemoryStore.changes.value++
        return SELF_ID
    }

    suspend fun deleteSelf(context: Context) {
        val id = SELF_ID
        SessionStore.locked(context) { db -> db.inTransaction {
            execSQL("UPDATE ambient_memory SET speaker_id=NULL,speaker_status='unidentified',speaker_score=0,speaker_self_coverage=NULL WHERE speaker_id=?", arrayOf(id))
            execSQL("DELETE FROM speaker_profile WHERE record_key=?", arrayOf(id))
        } }
        changes.value++
        MemoryStore.changes.value++
    }
}
