package com.locusable.admh.application.agent

import android.content.Context
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.tools.JsonSchema
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal class TaskCheckpoint(private val context: Context) {
    private val keys = mutableSetOf<String>()

    suspend fun <T : Any> run(config: AiConfig, input: JSONArray, tool: StructuredResultTool<T>, binding: String = "",
        execute: suspend (StructuredResultTool<T>) -> T): T {
        val material = JSONArray().put(config.baseUrl).put(config.model).put(tool.id)
            .put(com.locusable.admh.AppLanguage.generationInstructions()).put(tool.instructions)
            .put(com.locusable.admh.application.memory.JournalSkills.instructions(tool.id))
            .put(tool.description).put(tool.schema).put(input).put(binding).toString()
        val key = MessageDigest.getInstance("SHA-256").digest(material.toByteArray())
            .joinToString("") { "%02x".format(it) }
        keys.add(key)
        val now = System.currentTimeMillis()
        val cached = SessionStore.read(context) { db ->
            db.rawQuery("SELECT result FROM journal_checkpoint WHERE fingerprint=? AND created_at>=?",
                arrayOf(key,(now - 86400000L).toString())).use { if (it.moveToFirst()) it.getString(0) else null }
        }
        if (cached != null) {
            try {
                val args = JSONObject(cached)
                JsonSchema.validate(tool.id, tool.schema, args, "arguments")
                return tool.prepare(args)
            } catch (_: IllegalArgumentException) {
            } catch (_: org.json.JSONException) {
            }
        }
        var validated: String? = null
        val wrapped = StructuredResultTool(tool.id,tool.description,tool.instructions,tool.schema,tool.onSubmission) { args ->
            tool.prepare(args).also { validated = args.toString() }
        }
        val result = execute(wrapped)
        SessionStore.locked(context) { db ->
            db.execSQL("DELETE FROM journal_checkpoint WHERE created_at<?", arrayOf(now - 86400000L))
            db.execSQL("INSERT OR REPLACE INTO journal_checkpoint VALUES(?,?,?)",arrayOf<Any>(key,now,checkNotNull(validated)))
        }
        return result
    }

    suspend fun clear() = SessionStore.locked(context) { db ->
        for (key in keys) db.delete("journal_checkpoint","fingerprint=?",arrayOf(key))
    }
}
