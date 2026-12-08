package com.locusable.admh.data.memory

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.tools.canonicalJson
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal object TopicChanges {
    fun plan(db: SQLiteDatabase, id: String, revision: Int, title: String?, summary: String? = null): JSONObject {
        val before = requireNotNull(snapshot(db, id)) { "主题不存在" }
        require(before.getInt("revision") == revision) { "主题版本已变化，请重新读取" }
        val after = JSONObject(before.toString()).put("revision", revision + 1)
        if (summary != null) {
            require(before.getBoolean("closed")) { "主题尚未结束，结束后可更新摘要" }
            val text = summary.trim()
            require(text.length in 1..2000) { "主题摘要须为 1 至 2000 个字符" }
            require(text != before.getString("summary")) { "新摘要与当前摘要相同" }
            after.put("summary", text).put("draft", JSONObject.NULL).remove("summary_origin")
        } else if (title == null) after.put("present", false).put("dissolve_token", UUID.randomUUID().toString())
        else {
            val name = title.trim()
            require(name.isNotEmpty() && name.length <= 100) { "主题标题须为 1 至 100 个字符" }
            require(name != displayTitle(before)) { "新标题与当前标题相同" }
            after.put("title", name)
        }
        return change(id, before, after)
    }

    fun undo(db: SQLiteDatabase, change: JSONObject): JSONObject {
        verify(db, change, "after")
        val before = change.getJSONObject("after")
        val after = JSONObject(change.getJSONObject("before").toString())
            .put("revision", before.getInt("revision") + 1)
        if (!after.getBoolean("present")) after.put("dissolve_token", UUID.randomUUID().toString())
        if (!before.getBoolean("present") || before.getString("summary") != after.getString("summary")) {
            after.put("draft", JSONObject.NULL)
            if (after.optString("summary_origin") == "generated") after.put("summary_origin", "refresh")
        }
        return change(change.getString("id"), before, after)
    }

    fun verify(db: SQLiteDatabase, change: JSONObject, side: String = "before") {
        val id = change.getString("id")
        val expected = change.getJSONObject(side)
        val current = snapshot(db, id)
        if (expected.getBoolean("present")) {
            require(canonicalJson(current) == canonicalJson(expected)) { "主题已变化，请重新读取并提出变更" }
        } else {
            val token = expected.optString("dissolve_token")
            require(token.isNotBlank()) { "旧版解散未记录分组标记，无法安全撤销" }
            require(current == null && sources(expected).all { source ->
                db.rawQuery("""
                    SELECT 1 FROM memory_topic_standalone u
                    WHERE u.memory_id=? AND u.dissolve_token=? AND NOT EXISTS (
                        SELECT 1 FROM memory_topic_source s WHERE s.memory_id=u.memory_id
                    )
                """.trimIndent(), arrayOf(source, token)).use { it.moveToFirst() }
            }) { "主题原文已重新分组，无法恢复旧分组" }
        }
    }

    fun dissolve(db: SQLiteDatabase, id: String, token: String? = null) {
        db.execSQL("""
            INSERT INTO memory_topic_standalone(memory_id,dissolve_token)
            SELECT memory_id,? FROM memory_topic_source WHERE topic_id=?
        """.trimIndent(), arrayOf(token, id))
        db.execSQL("DELETE FROM memory_topic WHERE id=?", arrayOf(id))
    }

    fun apply(db: SQLiteDatabase, change: JSONObject): JSONObject {
        val id = change.getString("id")
        val before = change.getJSONObject("before")
        val after = change.getJSONObject("after")
        val present = after.getBoolean("present")
        if (!present) {
            val token = after.optString("dissolve_token")
            require(token.isNotBlank()) { "解散提案需要重新生成，请重新提出解散" }
            dissolve(db, id, token)
        } else if (before.getBoolean("present")) {
            db.execSQL("UPDATE memory_topic SET title=?,summary=?,revision=?,summary_origin=? WHERE id=?",
                arrayOf<Any>(after.getString("title"), after.getString("summary"), after.getInt("revision"),
                    after.optString("summary_origin"), id))
        } else {
            if (!after.getBoolean("closed")) {
                require(!db.rawQuery(
                    "SELECT 1 FROM memory_topic WHERE closed=0 OR (started_at,id)>(?,?) LIMIT 1",
                    arrayOf(after.getLong("started_at").toString(), id),
                ).use { it.moveToFirst() }) { "已有后续主题，不能恢复为进行中的主题" }
            }
            db.execSQL("""
                INSERT INTO memory_topic(id,title,summary,started_at,ended_at,revision,closed,provisional_title,summary_origin)
                VALUES(?,?,?,?,?,?,?,?,?)
            """.trimIndent(), arrayOf<Any>(id, after.getString("title"), after.getString("summary"),
                after.getLong("started_at"), after.getLong("ended_at"), after.getInt("revision"),
                if (after.getBoolean("closed")) 1 else 0, after.getString("provisional_title"), after.optString("summary_origin")))
            for (source in sources(after)) {
                db.execSQL("DELETE FROM memory_topic_standalone WHERE memory_id=?", arrayOf(source))
                db.execSQL("INSERT INTO memory_topic_source(memory_id,topic_id) VALUES(?,?)", arrayOf(source, id))
            }
        }
        if (present && before.optJSONObject("draft") != null && after.isNull("draft")) {
            db.execSQL("DELETE FROM memory_topic_draft WHERE topic_id=?", arrayOf(id))
        }
        MemoryTopics.changes.value++
        return JSONObject().put("id", id).put("title", displayTitle(after))
            .put("revision", after.getInt("revision")).put("dissolved", !present)
    }

    fun description(change: JSONObject): String {
        val before = change.getJSONObject("before")
        val after = change.getJSONObject("after")
        return when {
            !after.getBoolean("present") -> appText(R.string.approval_dissolve_topic, displayTitle(before), sources(before).size)
            !before.getBoolean("present") -> appText(R.string.approval_restore_topic, displayTitle(after), sources(after).size)
            before.getString("summary") != after.getString("summary") -> appText(
                R.string.approval_update_topic_summary, displayTitle(after),
                after.getString("summary").ifBlank { appText(R.string.approval_empty_topic_summary) })
            else -> appText(R.string.approval_rename_topic, displayTitle(before), displayTitle(after))
        }
    }

    private fun change(id: String, before: JSONObject, after: JSONObject) =
        JSONObject().put("kind", "topic").put("id", id).put("before", before).put("after", after)

    private fun displayTitle(topic: JSONObject) = topic.getString("title").ifBlank { topic.getString("provisional_title") }

    private fun sources(topic: JSONObject): List<String> {
        val ids = topic.getJSONArray("source_ids")
        return List(ids.length(), ids::getString)
    }

    private fun snapshot(db: SQLiteDatabase, id: String): JSONObject? {
        val topic = MemoryTopics.topic(db, id) ?: return null
        val draft = db.rawQuery(
            "SELECT cursor_at,cursor_id,title,summary,progress FROM memory_topic_draft WHERE topic_id=?", arrayOf(id),
        ).use {
            if (it.moveToFirst()) JSONObject().put("cursor_at", it.getLong(0)).put("cursor_id", it.getString(1))
                .put("title", it.getString(2)).put("summary", it.getString(3)).put("progress", JSONArray(it.getString(4))) else JSONObject.NULL
        }
        val origin = db.rawQuery("SELECT summary_origin FROM memory_topic WHERE id=?", arrayOf(id)).use {
            check(it.moveToFirst()); it.getString(0)
        }
        return JSONObject().put("present", true).put("title", topic.title).put("summary", topic.summary)
            .put("started_at", topic.startedAt).put("ended_at", topic.endedAt).put("revision", topic.revision)
            .put("closed", topic.closed).put("provisional_title", topic.provisionalTitle)
            .put("source_ids", JSONArray(MemoryTopics.sourceIds(db, id))).put("draft", draft)
            .apply { if (origin.isNotBlank()) put("summary_origin", origin) }
    }
}
