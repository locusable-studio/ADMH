package com.locusable.admh.data.session

import android.database.sqlite.SQLiteDatabase
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.conversation.ConversationToolStep
import org.json.JSONObject

internal data class HistoryMessage(val position: Long, val text: String, val fromUser: Boolean, val at: Long = 0L,
    val responseCompleted: Boolean = false, val reasoningSummary: String = "",
    val toolSteps: List<ConversationToolStep> = emptyList(), val processId: String = "", val turnId: String = "")
internal data class HistoryPage(val messages: List<HistoryMessage>, val hasOlder: Boolean)

internal object ConversationHistory {
    const val PAGE_SIZE = 25
    private const val visible = """(json_extract(payload,'$.role')='user' OR
        (json_extract(payload,'$.role')='assistant' AND json_type(payload,'$.responseItems') IS NULL))
        AND (length(trim(COALESCE(json_extract(payload,'$.content'),'')))>0 OR json_array_length(payload,'$.toolSteps')>0)"""

    fun page(db: SQLiteDatabase, session: String, before: Long = Long.MAX_VALUE, oldest: Long? = null): HistoryPage {
        val condition = if (oldest == null) "position<?" else "position>=?"
        val limit = if (oldest == null) "LIMIT ${PAGE_SIZE + 1}" else ""
        val rows = db.rawQuery("SELECT position,payload,run_id FROM harness_event WHERE session_id=? AND $condition AND $visible ORDER BY position DESC $limit",
            arrayOf(session, (oldest ?: before).toString())).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val position = cursor.getLong(0)
                    val event = JSONObject(cursor.getString(1))
                    val runId = cursor.getString(2)
                    val fromUser = event.getString("role") == "user"
                    val text = event.getString("content")
                    val steps = ConversationToolStep.read(event.optJSONArray("toolSteps")).map { step ->
                        when {
                            step.status == "awaiting_user" -> resolvedStep(db, session, runId, position, step)
                            step.status == "error" && step.name == "recall_conversation" && step.callId.isNotBlank() &&
                                wasDuplicateRecall(db, runId, step.callId) -> step.copy(status = "skipped")
                            else -> step
                        }
                    }
                    add(HistoryMessage(position, if (fromUser) userText(db, event, text) else assistantText(event), fromUser,
                        event.optLong("at"), event.optBoolean("responseCompleted"), event.optString("reasoningSummary"),
                        steps, event.optString("processId"), event.optString("turnId")))
                }
            }
        }
        val selected = if (oldest == null) rows.take(PAGE_SIZE) else rows
        val hasOlder = if (oldest == null) rows.size > PAGE_SIZE else db.rawQuery(
            "SELECT 1 FROM harness_event WHERE session_id=? AND position<? AND $visible LIMIT 1",
            arrayOf(session, oldest.toString())).use { it.moveToFirst() }
        return HistoryPage(selected.reversed(), hasOlder)
    }

    private fun wasDuplicateRecall(db: SQLiteDatabase, runId: String, callId: String): Boolean = db.rawQuery(
        "SELECT 1 FROM harness_call WHERE run_id=? AND call_id=? AND json_extract(result, '$.reason')='duplicate_recall'",
        arrayOf(runId, callId),
    ).use { it.moveToFirst() }

    private fun resolvedStep(db: SQLiteDatabase, session: String, runId: String, position: Long,
        step: ConversationToolStep): ConversationToolStep {
        val callId = step.callId.ifBlank {
            db.rawQuery("""
                SELECT json_extract(payload, '$.callId') FROM harness_event
                WHERE session_id=? AND position<? AND run_id=? AND json_extract(payload, '$.tool')=?
                ORDER BY position DESC LIMIT 1
            """.trimIndent(), arrayOf(session, position.toString(), runId, step.name)).use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }
        }
        if (callId.isBlank()) return step
        val status = db.rawQuery("""
            SELECT CASE WHEN json_type(payload, '$.toolResolution')='object'
                THEN json_extract(payload, '$.toolResolution.status') ELSE 'completed' END FROM harness_event
            WHERE session_id=? AND position>? AND run_id=? AND (json_extract(payload, '$.toolResolution.callId')=?
                OR json_extract(payload, '$.clarificationAnswer.questionId')=?)
            ORDER BY position DESC LIMIT 1
        """.trimIndent(), arrayOf(session, position.toString(), runId, callId,
            if (step.name == "ask_user") "$runId:$callId" else "")).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        } ?: if (step.callId.isBlank() && step.name != "ask_user") legacyApprovalStatus(db, runId, callId) else null
        return if (status == null) step else step.copy(status = status, resultCount = null)
    }

    private fun legacyApprovalStatus(db: SQLiteDatabase, runId: String, callId: String): String? {
        val prefix = "authorization:$callId:"
        return db.rawQuery("""
            SELECT result FROM harness_call WHERE run_id=? AND name='authorized_changes' AND result IS NOT NULL
                AND substr(call_id, 1, ?)=? AND length(call_id)>? AND substr(call_id, ?) NOT GLOB '*[^0-9]*'
            ORDER BY sequence DESC LIMIT 1
        """.trimIndent(), arrayOf(runId, prefix.length.toString(), prefix, prefix.length.toString(), (prefix.length + 1).toString())).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val result = JSONObject(cursor.getString(0))
            when (result.optString("status")) {
                "proposal_cancelled" -> if (result.optString("reason") == "授权已过期") "expired" else "cancelled"
                "error", "conflict", "denied" -> "error"
                else -> "completed"
            }
        }
    }

    fun assistantText(event: JSONObject): String =
        if (isRetiredContextNotice(event)) "" else event.optString("content")

    fun isRetiredContextNotice(event: JSONObject): Boolean =
        event.optString("role") == "assistant" && event.optBoolean("taskEnded") && !event.optBoolean("responseCompleted") &&
            !event.optBoolean("modelReply") && event.optString("content") in retiredContextNotices

    private val retiredContextNotices = setOf(
        "任务内容太多，无法继续。已完成的修改已保留。请缩小请求范围，或开启新对话。",
        "This task is too large to continue. Completed changes were kept. Send a narrower request or start a new conversation.",
        "这项任务超出了模型的上下文限制。已完成的修改已保留，你可以在这里发一条更具体的请求。",
        "This task exceeded the model’s context limit. Completed changes were kept. You can send a more specific request here.",
    )

    fun userText(db: SQLiteDatabase, event: JSONObject, fallback: String): String {
        val answer = event.optJSONObject("clarificationAnswer") ?: return fallback
        val questionId = answer.optString("questionId")
        if (answer.has("approval")) return approvalText(db, questionId, fallback)
        val runId = questionId.substringBefore(':')
        val callId = questionId.substringAfter(':', "")
        val arguments = if (runId.isNotBlank() && callId.isNotBlank()) {
            db.rawQuery("SELECT arguments FROM harness_call WHERE run_id=? AND call_id=? AND name='ask_user'",
                arrayOf(runId, callId)).use { cursor ->
                if (cursor.moveToFirst()) JSONObject(cursor.getString(0)) else null
            }
        } else null
        val replies = answer.optJSONArray("answers")
        if (replies == null) {
            val title = arguments?.optString("question").orEmpty().ifBlank { answer.optString("question") }
            if (title.isBlank()) return fallback
            return questionText(title, arguments?.optString("detail").orEmpty(), arguments?.optJSONArray("options"), fallback)
        }
        val questions = arguments?.optJSONArray("questions")
        return (0 until replies.length()).joinToString("\n\n") { index ->
            val reply = replies.getJSONObject(index)
            val question = questions?.optJSONObject(index) ?: arguments?.takeIf { questions == null && index == 0 }
            val title = reply.optString("question")
            val detail = question?.optString("detail").orEmpty()
            val options = question?.optJSONArray("options")
            val selected = reply.optJSONArray("selected")
            val response = if (reply.optBoolean("skipped")) appText(R.string.question_skipped) else buildList {
                if (selected != null) for (i in 0 until selected.length()) add(selected.getString(i))
                reply.optString("custom").takeIf { it.isNotBlank() }?.let(::add)
            }.joinToString("\n")
            questionText(title, detail, options, response)
        }.ifBlank { fallback }
    }

    private fun approvalText(db: SQLiteDatabase, questionId: String, fallback: String): String {
        val sourceId = questionId.substringBefore(':')
        val callId = questionId.substringAfter(':', "")
        if (sourceId.isBlank() || callId.isBlank()) return fallback
        val changes = db.rawQuery("""
            SELECT c.result FROM harness_run r JOIN harness_call c ON c.run_id=r.id
            WHERE r.source_id=? AND c.call_id=? AND c.result IS NOT NULL
        """.trimIndent(), arrayOf(sourceId, callId)).use { cursor ->
            if (!cursor.moveToFirst()) return fallback
            val result = JSONObject(cursor.getString(0))
            if (result.optString("status") != "awaiting_user") return fallback
            result.optJSONArray("changes")
        }
        if (changes == null || changes.length() == 0) return fallback
        return questionText(appText(R.string.approval_title), "", changes, fallback)
    }

    private fun questionText(title: String, detail: String, options: org.json.JSONArray?, response: String): String =
        buildList {
            add(title)
            if (detail.isNotBlank()) add(detail)
            if (options != null) for (i in 0 until options.length()) add("• ${options.getString(i)}")
            add("")
            add(appText(R.string.question_history_answer))
            add(response)
        }.joinToString("\n")
}
