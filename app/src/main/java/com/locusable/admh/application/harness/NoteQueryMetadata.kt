package com.locusable.admh.application.harness

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.data.RecordStorage
import org.json.JSONArray
import org.json.JSONObject

internal object NoteQueryMetadata {
    fun add(context: Context, db: SQLiteDatabase, output: JSONObject) {
        val id = output.getString("id")
        val note = RecordStorage.read(context, id) ?: return
        val updated = db.rawQuery("""
            SELECT c.created_at, json_extract(s.value, '$.after'), json_extract(s.value, '$.before') FROM harness_change c, json_each(c.snapshots) s
            WHERE json_extract(s.value, '$.id')=? ORDER BY c.created_at DESC, c.rowid DESC
        """.trimIndent(), arrayOf(note.sourceId)).use { cursor ->
            var time: Long? = null
            while (cursor.moveToNext()) {
                val snapshot = RecordStorage.entry(JSONObject(cursor.getString(1)), id)
                val previous = if (cursor.isNull(2)) null else RecordStorage.entry(JSONObject(cursor.getString(2)), id)
                if (snapshot?.optInt("revision", -1) == note.revision && previous?.optInt("revision", -1) != note.revision) {
                    time = cursor.getLong(0)
                    break
                }
            }
            time
        }
        val automaticUpdated = RecordStorage.entry(RecordStorage.metadata(context, id), id)
            ?.takeIf { it.optInt("automaticUpdatedRevision", -1) == note.revision }?.optLong("updatedAt")?.takeIf { it > 0 }
        output.put("created_at", note.createdAt).put("updated_at", updated ?: automaticUpdated ?: JSONObject.NULL)

            .put("updated_at_basis", if (updated != null) "last_harness_change" else if (automaticUpdated != null) "automatic_update" else "unknown")
            .put("memory_sources", JSONArray(note.memorySources.mapNotNull { memoryId ->
                MemoryStore.read(db, memoryId)?.let { memory -> JSONObject().put("id", memory.id)
                    .put("started_at", memory.startedAt).put("ended_at", memory.endedAt) }
            }))
    }
}
