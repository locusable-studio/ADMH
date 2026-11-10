package com.locusable.cuip.application.conversation

import android.content.Context
import com.locusable.cuip.agent.CardTask
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.data.RecordStorage
import com.locusable.cuip.data.RecordStorage.database
import com.locusable.cuip.data.RecordStorage.directory
import com.locusable.cuip.data.RecordStorage.get
import com.locusable.cuip.data.RecordStorage.list
import com.locusable.cuip.data.RecordStorage.markChanged
import com.locusable.cuip.data.RecordStorage.metadata
import com.locusable.cuip.data.RecordStorage.mutex
import com.locusable.cuip.data.RecordStorage.persist
import com.locusable.cuip.data.RecordStorage.read
import com.locusable.cuip.data.RecordStorage.validId
import com.locusable.cuip.data.RecordStorage.write
import com.locusable.cuip.domain.authorization.ConfirmationSession
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.text.hasTranscriptContent
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object ConversationCoordinator {
    internal data class OperationNotice(val directory: String, val message: String, val at: Long = System.currentTimeMillis())
    internal val sessionChanges = kotlinx.coroutines.flow.MutableStateFlow(0L)
    internal data class Message(val text: String, val fromUser: Boolean)

    internal fun messages(context: Context): List<Message> {
        val history = history(context)
        return (0 until history.length()).map {
            val message = history.getJSONObject(it)
            Message(message.getString("content"), message.getString("role") == "user")
        }
    }

    private val sessionHistory = mutableMapOf<String, LinkedHashMap<String, org.json.JSONArray>>()

    internal fun history(context: Context): org.json.JSONArray = synchronized(sessionHistory) {
        org.json.JSONArray().also { result ->
            sessionHistory[context.filesDir.absolutePath]?.values?.toList()?.takeLast(12)?.forEach { turns ->
                for (index in 0 until turns.length()) result.put(JSONObject(turns.getJSONObject(index).toString()))
            }
        }
    }

    internal fun rememberResult(context: Context, source: JSONObject, message: String) {
        if (source.optLong("createdAt") <= closedConversationAt(context)) return
        val messages = org.json.JSONArray()
        val turns = source.optJSONArray("conversationTurns")
        if (turns == null) messages.put(JSONObject().put("role", "user").put("content", source.getString("text")))
        else for (index in 0 until turns.length()) {
            val turn = turns.getJSONObject(index)
            if (turn.optString("replyTo").isNotBlank()) messages.put(JSONObject().put("role", "assistant").put("content", turn.getString("replyTo")))
            messages.put(JSONObject().put("role", "user").put("content", turn.getString("text")))
        }
        messages.put(JSONObject().put("role", "assistant").put("content", message))
        synchronized(sessionHistory) {
            if (source.optLong("createdAt") <= closedConversationAt(context)) return
            val history = sessionHistory.getOrPut(context.filesDir.absolutePath) { linkedMapOf() }
            history[source.getString("id")] = messages
            while (history.size > 12) history.remove(history.keys.first())
            sessionChanges.value += 1
        }
    }

    internal val operationNotice = kotlinx.coroutines.flow.MutableStateFlow<OperationNotice?>(null)
    internal fun notifyOperation(context: Context, source: JSONObject, message: String) {
        if (source.optLong("createdAt") <= closedConversationAt(context)) return
        rememberResult(context, source, message)
        operationNotice.value = OperationNotice(context.filesDir.absolutePath, message)
    }

    internal val confirmationSessions get() = ConfirmationSession.revisions
    internal val confirmationSession get() = ConfirmationSession.current
    internal fun endConfirmationSession() = ConfirmationSession.end()

    internal suspend fun discardClosedConfirmations(context: Context) = withContext(Dispatchers.IO) {
        mutex.withLock {
            for (id in database(context).sourceIds()) {
                val root = metadata(context, id) ?: continue
                val pending = root.optJSONObject("operationConfirmation") ?: continue
                if (pending.optString("session") == confirmationSession && pending.optLong("expiresAt") > System.currentTimeMillis()) continue
                if (!root.optBoolean("manualOperation") && pending.optString("session") == confirmationSession) notifyOperation(context, root, appText(R.string.operation_expired))
                root.remove("operationConfirmation")
                root.put("authorizationCancelled", true)
                root.remove("intakeReview")
                root.put("aiState", "ready").put("archived", true).put("revision", root.optInt("revision") + 1)
                persist(context, id, root)
                markChanged(context, id)
            }
        }
    }

    internal fun closeConversation(context: Context) {
        context.getSharedPreferences("conversation_visibility", Context.MODE_PRIVATE).edit()
            .putLong(context.filesDir.absolutePath, System.currentTimeMillis()).apply()
        synchronized(sessionHistory) {
            sessionHistory.remove(context.filesDir.absolutePath)
            sessionChanges.value += 1
        }
        operationNotice.value = null
        RecordStorage.invalidate()
    }

    private fun closedConversationAt(context: Context): Long =
        context.getSharedPreferences("conversation_visibility", Context.MODE_PRIVATE)
            .getLong(context.filesDir.absolutePath, 0L)

    internal fun visibleConversation(context: Context, records: List<CardRecord>): CardRecord? {
        val closedAt = closedConversationAt(context)
        return records.firstOrNull { !it.archived && !it.intakeComplete && it.createdAt > closedAt }
    }

    internal suspend fun conversation(context: Context): CardRecord? = visibleConversation(context, list(context))

    internal suspend fun routeTask(context: Context, expected: CardRecord, task: CardTask): CardRecord =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val current = checkNotNull(read(context, expected.id))
                check(current.revision == expected.revision && current.aiState == "pending" && !current.archived)
                val root = checkNotNull(metadata(context, expected.id))
                val turns = root.optJSONArray("conversationTurns")
                if (task in setOf(CardTask.RECORD, CardTask.OPERATE, CardTask.QUERY) &&
                    turns != null && turns.length() > 0) {
                    root.put("activeSourceStart", turns.length() - 1)
                        .put("text", turns.getJSONObject(turns.length() - 1).getString("text"))
                    root.remove("proposedDrafts")
                }
                val effective = if (task == CardTask.CONTINUE)
                    root.optString("taskRoute").takeIf { it in setOf("RECORD", "OPERATE", "QUERY") } ?: task.name else task.name
                root.put("taskRoute", effective).put("revision", current.revision + 1)
                persist(context, expected.id, root)
                markChanged(context, expected.id)
                checkNotNull(read(context, expected.id))
            }
        }

    internal suspend fun routedTask(context: Context, id: String): CardTask =
        withContext(Dispatchers.IO) {
            mutex.withLock { CardTask.valueOf(checkNotNull(metadata(context, id)).getString("taskRoute")) }
        }

    internal suspend fun conversationIssue(context: Context, id: String): String = withContext(Dispatchers.IO) {
        mutex.withLock { metadata(context, id)?.optJSONObject("intakeReview")?.let { it.optString("question").ifBlank { it.optString("issue", "other") } } ?: "other" }
    }

    internal suspend fun confirmationDetails(context: Context, id: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            metadata(context, id)?.takeIf { it.has("operationConfirmation") }
                ?.optJSONObject("intakeReview")?.optString("details").orEmpty()
        }
    }

    internal suspend fun appendConversation(context: Context, id: String, expectedRevision: Int, turnId: String,
        samples: FloatArray, text: String): String? = withContext(Dispatchers.IO) {
        if (!hasTranscriptContent(text)) return@withContext null
        require(validId(id) && validId(turnId) && samples.isNotEmpty())
        mutex.withLock {
            val current = checkNotNull(read(context, id)) { "待补充记录已不存在" }
            val root = checkNotNull(metadata(context, id))
            if (root.optBoolean("authorizationCancelled")) return@withLock null
            val authorization = root.optJSONObject("operationConfirmation")
            if (authorization != null && (authorization.optString("session") != confirmationSession ||
                    authorization.optLong("expiresAt") <= System.currentTimeMillis())) {
                root.remove("operationConfirmation")
                root.remove("intakeReview")
                root.put("authorizationCancelled", true).put("archived", true).put("aiState", "ready")
                    .put("revision", current.revision + 1)
                persist(context, id, root)
                markChanged(context, id)
                return@withLock null
            }
            val turns = root.optJSONArray("conversationTurns") ?: org.json.JSONArray()
                .put(JSONObject().put("text", current.text).put("at", current.createdAt))
            if ((0 until turns.length()).any { turns.getJSONObject(it).optString("id") == turnId }) return@withLock id
            check(!current.archived && current.revision == expectedRevision &&
                current.aiState in setOf("needs_confirmation", "error", "awaiting_model")) { "对话已更新，补充录音已保留" }
            val previous = current.audio.readBytes()
            check(previous.size >= 44)
            val buffer = ByteBuffer.allocate(previous.size + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(previous)
            samples.forEach { buffer.putShort((it * 32768f).toInt().coerceIn(-32768, 32767).toShort()) }
            buffer.putInt(4, buffer.capacity() - 8).putInt(40, buffer.capacity() - 44)
            val folder = File(directory(context), ".conversation-audio/$id").apply { check(mkdirs() || isDirectory) }
            val audio = File(folder, "$turnId.wav")
            write(audio, buffer.array())
            turns.put(JSONObject().put("id", turnId).put("text", text.trim()).put("at", turnId.substringBefore('-').toLong())
                .put("replyTo", root.optJSONObject("intakeReview")?.optString("question").orEmpty()))
            root.put("conversationTurns", turns).put("conversationAudio", turnId)
                .put("text", turns.joinUserText(root.optInt("activeSourceStart", 0))).put("aiState", "pending").put("aiError", "")
                .put("category", "pending").put("revision", current.revision + 1)
                .put("reminderAt", 0).put("reminderState", "none")
            val pending = root.optJSONObject("operationConfirmation")
            if (pending == null) root.put("confirmationSession", confirmationSession)
            if (pending != null) {
                val answer = text.lowercase(java.util.Locale.ROOT).trim().trimEnd('。', '！', '!', '.', '，', ',').trim()
                when (answer) {
                    "确认", "确认执行", "确认归档", "确认完成", "确定", "是的", "对", "对的", "confirm", "yes" -> {
                        if (pending.optString("session") == confirmationSession && pending.getLong("expiresAt") > System.currentTimeMillis()) {
                            root.put("text", pending.getString("source"))
                            pending.put("approved", true)
                        } else {
                            root.remove("operationConfirmation")
                            root.put("aiState", "needs_confirmation").put("intakeReview", JSONObject()
                                .put("question", appText(R.string.operation_expired)))
                        }
                    }
                    "取消", "取消操作", "不确认", "不要", "算了", "cancel", "no" -> {
                        root.remove("operationConfirmation")
                        root.put("aiState", "ready").put("archived", true)
                        if (!root.optBoolean("manualOperation")) notifyOperation(context, root, appText(R.string.operation_cancelled))
                    }
                    else -> {
                        root.remove("operationConfirmation")
                        root.put("confirmationSession", confirmationSession)
                    }
                }
            }
            root.remove("proposedDrafts")
            if (root.optString("aiState") == "pending") root.remove("intakeReview")
            persist(context, id, root)
            markChanged(context, id)
            if (current.audio.parentFile == folder && current.audio != audio) current.audio.delete()
            id
        }
    }

    private fun org.json.JSONArray.joinUserText(start: Int) = (start until length()).joinToString("\n") { getJSONObject(it).getString("text") }

    internal suspend fun confirmationDeadline(context: Context, id: String): Long? = withContext(Dispatchers.IO) {
        mutex.withLock { metadata(context, id)?.optJSONObject("operationConfirmation")?.optLong("expiresAt") }
    }

    internal suspend fun confirmedOperations(context: Context, id: String): List<JSONObject>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val confirmation = metadata(context, id)?.optJSONObject("operationConfirmation")
            confirmation?.takeIf { it.optBoolean("approved") && it.optString("session") == confirmationSession }?.getJSONArray("drafts")?.let { drafts ->
                (0 until drafts.length()).map { drafts.getJSONObject(it) }
            }
        }
    }

    internal suspend fun turns(context: Context, record: CardRecord): List<ConversationTurn> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val turns = metadata(context, record.id)?.optJSONArray("conversationTurns")
                ?: return@withLock listOf(ConversationTurn(record.text, ""))
            (0 until turns.length()).map { index ->
                val turn = turns.getJSONObject(index)
                ConversationTurn(turn.getString("text"), turn.optString("replyTo"))
            }
        }
    }

    internal suspend fun modelMessages(context: Context, record: CardRecord): org.json.JSONArray = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = metadata(context, record.id)
            val messages = org.json.JSONArray(root?.optJSONArray("conversationHistory")?.toString() ?: "[]")
            val turns = root?.optJSONArray("conversationTurns")
            if (turns == null) messages.put(JSONObject().put("role", "user").put("content", record.text))
            else for (index in 0 until turns.length()) {
                val turn = turns.getJSONObject(index)
                if (turn.optString("replyTo").isNotBlank()) messages.put(JSONObject().put("role", "assistant").put("content", turn.getString("replyTo")))
                messages.put(JSONObject().put("role", "user").put("content", turn.getString("text")))
            }
            messages
        }
    }

    internal suspend fun conversationContext(context: Context, id: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = metadata(context, id) ?: return@withLock null
            val turns = root.optJSONArray("conversationTurns") ?: return@withLock null
            org.json.JSONArray().apply {
                for (index in root.optInt("activeSourceStart", 0) until turns.length()) put(turns.getJSONObject(index))
            }.toString()
        }
    }

}
