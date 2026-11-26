package com.locusable.admh.application.conversation

import android.content.Context
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.RecordStorage
import com.locusable.admh.data.RecordStorage.database
import com.locusable.admh.data.RecordStorage.get
import com.locusable.admh.data.RecordStorage.list
import com.locusable.admh.data.RecordStorage.markChanged
import com.locusable.admh.data.RecordStorage.metadata
import com.locusable.admh.data.RecordStorage.mutex
import com.locusable.admh.data.RecordStorage.persist
import com.locusable.admh.data.RecordStorage.read
import com.locusable.admh.data.RecordStorage.validId
import com.locusable.admh.data.session.ConversationHistory
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.domain.authorization.ConfirmationSession
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ClarificationAnswer
import com.locusable.admh.domain.conversation.ClarificationPrompt
import com.locusable.admh.domain.conversation.ClarificationQuestion
import com.locusable.admh.domain.conversation.OperationApproval
import com.locusable.admh.domain.conversation.ConversationLimit
import com.locusable.admh.domain.text.hasTranscriptContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object ConversationCoordinator {
    internal suspend fun sessionMessages(context: Context, current: CardRecord? = null): List<Message> = SessionStore.locked(context) { db ->
        val messages = SessionStore.visibleMessagesLocked(context).mapTo(mutableListOf()) { Message(it.text, it.fromUser, it.references) }
        if (current?.agentSessionId?.isNotBlank() == true) {
            val root = metadata(context, current.id)
            if (root != null && !root.optBoolean("archived")) {
                val turns = root.optJSONArray("conversationTurns") ?: org.json.JSONArray().put(JSONObject().put("text", root.getString("text")))
                val consumed = SessionStore.findLocked(db, current.id)?.inputCount ?: 0
                for (index in consumed until turns.length()) messages.add(Message(turns.getJSONObject(index).getString("text"), true))
            }
        }
        messages
    }
    internal data class MessagePage(val session: String?, val messages: List<Message>, val oldest: Long?, val hasOlder: Boolean,
        val completedReplyTo: Long? = null)

    internal suspend fun sessionPage(context: Context, current: CardRecord?, windowSession: String?, oldest: Long?): MessagePage = SessionStore.locked(context) { db ->
        val session = SessionStore.currentSessionLocked(context) ?: return@locked MessagePage(null, emptyList(), null, false)
        val page = com.locusable.admh.data.session.ConversationHistory.page(db, session,
            oldest = oldest.takeIf { session == windowSession })
        val messages = page.messages.mapTo(mutableListOf()) {
            Message(it.text, it.fromUser, key = "event:${it.position}", at = it.at,
                reasoningSummary = it.reasoningSummary, toolSteps = it.toolSteps, processId = it.processId)
        }
        if (current?.agentSessionId == session) {
            val root = metadata(context, current.id)
            if (root != null && !root.optBoolean("archived")) {
                val turns = root.optJSONArray("conversationTurns") ?: org.json.JSONArray().put(JSONObject().put("text", root.getString("text")))
                val consumed = SessionStore.findLocked(db, current.id)?.inputCount ?: 0
                for (index in consumed until turns.length()) {
                    val turn = turns.getJSONObject(index)
                    val text = ConversationHistory.userText(db, turn, turn.getString("text"))
                    messages.add(Message(text, true, key = "pending:${current.id}:$index", at = turn.optLong("at", root.optLong("createdAt"))))
                }
            }
        }
        val completedReplyTo = if (messages.size == page.messages.size && page.messages.lastOrNull()?.responseCompleted == true) {
            page.messages.lastOrNull { it.fromUser }?.at
        } else null
        MessagePage(session, messages, page.messages.firstOrNull()?.position, page.hasOlder, completedReplyTo)
    }

    internal data class OperationNotice(val directory: String, val message: String, val at: Long = System.currentTimeMillis())
    internal val sessionChanges = kotlinx.coroutines.flow.MutableStateFlow(0L)
    internal data class Message(val text: String, val fromUser: Boolean,
        val references: List<com.locusable.admh.domain.conversation.NoteReference> = emptyList(), val key: String = "",
        val at: Long = 0L, val reasoningSummary: String = "",
        val toolSteps: List<com.locusable.admh.domain.conversation.ConversationToolStep> = emptyList(), val processId: String = "")

    internal fun messages(context: Context): List<Message> {
        val history = history(context)
        return (0 until history.length()).map {
            val message = history.getJSONObject(it)
            Message(message.getString("content"), message.getString("role") == "user")
        }
    }

    private val sessionTraces = mutableMapOf<String, LinkedHashMap<String, org.json.JSONArray>>()
    private val sessionHistory = mutableMapOf<String, LinkedHashMap<String, org.json.JSONArray>>()

    internal fun history(context: Context): org.json.JSONArray = synchronized(sessionHistory) {
        org.json.JSONArray().also { result ->
            sessionHistory[context.filesDir.absolutePath]?.values?.toList()?.takeLast(12)?.forEach { turns ->
                for (index in 0 until turns.length()) result.put(JSONObject(turns.getJSONObject(index).toString()))
            }
        }
    }

    internal fun modelHistory(context: Context): org.json.JSONArray = synchronized(sessionHistory) {
        org.json.JSONArray().also { result ->
            sessionHistory[context.filesDir.absolutePath]?.forEach { (id, visible) ->
                val trace = sessionTraces[context.filesDir.absolutePath]?.get(id) ?: visible
                for (index in 0 until trace.length()) result.put(JSONObject(trace.getJSONObject(index).toString()))
            }
        }
    }

    internal suspend fun publishExecution(context: Context, expected: CardRecord, message: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = metadata(context, expected.id) ?: return@withLock
            if (root.optInt("revision") != expected.revision) return@withLock
            notifyOperation(context, root, message)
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
            val id = source.getString("id")
            history[id] = messages
            source.optJSONArray("agentMessages")?.let { events ->
                val trace = org.json.JSONArray()
                val start = source.optJSONArray("conversationHistory")?.length() ?: 0
                for (index in start until events.length()) trace.put(JSONObject(events.getJSONObject(index).toString()))
                trace.put(JSONObject().put("role", "assistant").put("content", message))
                val traces = sessionTraces.getOrPut(context.filesDir.absolutePath) { linkedMapOf() }
                traces[id] = trace
                while (traces.size > 12) traces.remove(traces.keys.first())
            }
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

    internal suspend fun closeConversation(context: Context, beforeTurnAt: Long? = null) {
        val cutoff = SessionStore.markClosed(context)
        SessionStore.locked(context) { SessionStore.closeLocked(context, cutoff) }
        com.locusable.admh.data.settings.StoragePreferences.get(context, "conversation_visibility").edit()
            .putLong(context.filesDir.absolutePath, maxOf(closedConversationAt(context), beforeTurnAt?.minus(1) ?: System.currentTimeMillis())).apply()
        synchronized(sessionHistory) {
            sessionHistory.remove(context.filesDir.absolutePath)
            sessionTraces.remove(context.filesDir.absolutePath)
            sessionChanges.value += 1
        }
        operationNotice.value = null
        RecordStorage.invalidate()
    }

    internal suspend fun prepareNextTurn(context: Context, current: CardRecord?, beforeTurnAt: Long? = null): CardRecord? {
        if (current?.agentSessionId?.isNotBlank() == true) return current
        val count = if (current == null) ConversationLimit.userTurns(modelHistory(context)) else withContext(Dispatchers.IO) {
            mutex.withLock { metadata(context, current.id)?.let(ConversationLimit::turns) ?: 0 }
        }
        if (count < ConversationLimit.MAX_TURNS) return current
        if (current != null) {
            mutex.withLock {
                val root = metadata(context, current.id) ?: return@withLock
                if (root.optInt("revision") != current.revision || !root.has("operationConfirmation")) return@withLock
                root.remove("operationConfirmation")
                root.remove("intakeReview")
                root.put("authorizationCancelled", true).put("aiState", "ready").put("archived", true)
                    .put("revision", current.revision + 1)
                persist(context, current.id, root)
                markChanged(context, current.id)
            }
        }
        endConfirmationSession()
        closeConversation(context, beforeTurnAt)
        return null
    }

    private fun closedConversationAt(context: Context): Long =
        com.locusable.admh.data.settings.StoragePreferences.get(context, "conversation_visibility")
            .getLong(context.filesDir.absolutePath, 0L)

    internal suspend fun visibleConversation(context: Context, records: List<CardRecord>): CardRecord? =
        withContext(Dispatchers.IO) {
            val closedAt = closedConversationAt(context)
            records.firstOrNull { it.agentSessionId.isNotBlank() && !it.archived && !it.intakeComplete && it.createdAt > closedAt }
        }


    internal suspend fun conversation(context: Context): CardRecord? = visibleConversation(context, list(context))

    internal suspend fun checkpoint(context: Context, expected: CardRecord, messages: org.json.JSONArray) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val root = metadata(context, expected.id) ?: return@withLock
                if (root.optInt("revision") != expected.revision || root.optBoolean("authorizationCancelled")) return@withLock
                root.put("agentMessages", org.json.JSONArray(messages.toString()))
                    .put("agentTurnCount", root.optJSONArray("conversationTurns")?.length() ?: 1)
                database(context).saveConversationCheckpoint(expected.id, root)
            }
        }

    internal suspend fun conversationIssue(context: Context, id: String): String = withContext(Dispatchers.IO) {
        mutex.withLock { metadata(context, id)?.optJSONObject("intakeReview")?.let { it.optString("question").ifBlank { it.optString("issue", "other") } } ?: "other" }
    }

    internal suspend fun operationApproval(context: Context, record: CardRecord): OperationApproval? =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val root = metadata(context, record.id) ?: return@withLock null
                if (root.optInt("revision") != record.revision) return@withLock null
                operationApproval(root, record)
            }
        }

    private fun operationApproval(root: JSONObject, record: CardRecord): OperationApproval? {
        if (record.archived || record.aiState != "needs_confirmation") return null
        val approval = root.optJSONObject("operationConfirmation") ?: return null
        val callId = approval.optString("callId").ifBlank { return null }
        val changes = approval.optJSONArray("changes") ?: return null
        val expiresAt = if (approval.optString("session") == ConfirmationSession.current)
            approval.optLong("expiresAt") else 0L
        return OperationApproval("${record.id}:$callId", List(changes.length(), changes::getString), expiresAt)
    }

    internal suspend fun clarification(context: Context, record: CardRecord): ClarificationPrompt? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = metadata(context, record.id) ?: return@withLock null
            if (root.optInt("revision") != record.revision) return@withLock null
            clarification(root, record)
        }
    }

    private fun clarification(root: JSONObject, record: CardRecord): ClarificationPrompt? {
        if (record.agentSessionId.isBlank() || record.archived || record.aiState != "needs_confirmation") return null
        val review = root.optJSONObject("intakeReview") ?: return null
        val authorization = root.optJSONObject("operationConfirmation")
        if (authorization?.optBoolean("harness") == true) {
            if (authorization.has("callId")) return null
            if (authorization.optString("session") != ConfirmationSession.current ||
                authorization.optLong("expiresAt") <= System.currentTimeMillis()) return null
            return ClarificationPrompt(
                "authorization:${record.id}:${record.revision}",
                listOf(appText(R.string.operation_confirm_action), appText(R.string.cancel)),
            )
        }
        val storedOptions = review.optJSONArray("options")
        val id = review.optString("questionId").ifBlank { return null }
        val options = storedOptions?.let { values ->
            List(values.length()) { values.getString(it) }.filter(::hasTranscriptContent)
        }.orEmpty()
        val questions = review.optJSONArray("questions")?.let { batch ->
            List(batch.length()) { index ->
                val question = batch.getJSONObject(index)
                val labels = question.optJSONArray("options")?.let { List(it.length(), it::getString) }.orEmpty()
                ClarificationQuestion(question.getString("question"), question.optString("detail"), labels, question.optBoolean("multiple"))
            }
        } ?: listOf(ClarificationQuestion(review.optString("question"), options = options))
        return ClarificationPrompt(id, options, questions)
    }

    internal suspend fun appendConversation(context: Context, id: String, expectedRevision: Int, turnId: String,
        samples: FloatArray, text: String, answer: ClarificationAnswer? = null, typedInput: Boolean = false,
        allowChatWrites: Boolean = false,
    ): String? = withContext(Dispatchers.IO) {
        if (if (typedInput) text.isBlank() else !hasTranscriptContent(text)) return@withContext null
        require(validId(id) && validId(turnId) && samples.isNotEmpty())
        mutex.withLock {
            val current = checkNotNull(read(context, id)) { "待补充记录已不存在" }
            val root = checkNotNull(metadata(context, id))
            if (root.optBoolean("authorizationCancelled")) return@withLock null
            if (root.optString("harnessSessionId").isNotBlank()) {
                if (current.archived || current.intakeComplete) return@withLock null
                val turns = root.optJSONArray("conversationTurns") ?: org.json.JSONArray()
                    .put(JSONObject().put("text", current.text).put("at", current.createdAt))
                if ((0 until turns.length()).any { turns.getJSONObject(it).optString("id") == turnId }) return@withLock id
                val approval = operationApproval(root, current)
                val decision = answer?.approve
                val replies = answer?.replies
                var batchAnswer: org.json.JSONArray? = null
                if (decision != null) {
                    if (approval?.id != answer.questionId || current.revision != expectedRevision ||
                        (decision && approval.expiresAt <= System.currentTimeMillis())) return@withLock null
                } else if (answer != null) {
                    val question = clarification(root, current)
                    if (question?.id != answer.questionId) return@withLock null
                    if (replies != null) {
                        if (question.questions.isEmpty() || replies.size != question.questions.size) return@withLock null
                        val items = org.json.JSONArray()
                        for ((item, reply) in question.questions.zip(replies)) {
                            val selected = reply.selected
                            val custom = reply.custom.trim()
                            if (custom.length > 1000 || selected.distinct().size != selected.size ||
                                selected.any { it !in item.options } || (!item.multiple && selected.size + (if (custom.isEmpty()) 0 else 1) > 1) ||
                                (reply.skipped != (selected.isEmpty() && custom.isEmpty()))) return@withLock null
                            items.put(JSONObject().put("question", item.question).put("selected", org.json.JSONArray(selected))
                                .put("custom", custom).put("skipped", reply.skipped))
                        }
                        batchAnswer = items
                    } else if (root.optJSONObject("intakeReview")?.has("questions") == true || (answer.selected && text !in question.options)) {
                        return@withLock null
                    }
                }
                // Only a reply to a validated question keeps its current task's authority.
                if (answer == null) SessionStore.setWriteAccess(root, allowChatWrites)
                val questionText = root.optJSONObject("intakeReview")?.optString("question").orEmpty()
                turns.put(JSONObject().put("id", turnId).put("text", text.trim()).put("at", turnId.substringBefore('-').toLong())
                    .put("replyTo", questionText).apply {
                        if (answer != null) put("clarificationAnswer", JSONObject()
                            .put("questionId", answer.questionId).put("question", questionText)
                            .apply {
                                if (batchAnswer != null) put("answers", batchAnswer)
                                else put(if (answer.selected) "selected" else "custom", text.trim())
                                if (decision != null) put("approval", decision)
                            })
                    })
                root.put("conversationTurns", turns).put("text", turns.joinUserText(0)).put("aiState", "pending")
                    .put("aiError", "").put("category", "pending").put("revision", current.revision + 1)
                    .put("durationMillis", current.durationMillis + samples.size / 16)
                root.remove("intakeReview")
                root.remove("harnessListening")
                persist(context, id, root)
                markChanged(context, id)
                return@withLock id
            }
            if (answer != null) return@withLock null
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
            ConversationLimit.requireRoom(ConversationLimit.turns(root))
            check(!current.archived && current.revision == expectedRevision &&
                current.aiState in setOf("needs_confirmation", "error", "awaiting_model")) { "对话已更新，补充录音已保留" }
            turns.put(JSONObject().put("id", turnId).put("text", text.trim()).put("at", turnId.substringBefore('-').toLong())
                .put("replyTo", root.optJSONObject("intakeReview")?.optString("question").orEmpty()))
            root.put("conversationTurns", turns).put("durationMillis", current.durationMillis + samples.size / 16)
                .put("text", turns.joinUserText(0)).put("aiState", "pending").put("aiError", "")
                .put("category", "pending").put("revision", current.revision + 1)
                .put("reminderAt", 0).put("reminderState", "none")
            val pending = root.optJSONObject("operationConfirmation")
            pending?.put("approved", false)
            if (pending == null) root.put("confirmationSession", confirmationSession)
            root.remove("proposedDrafts")
            if (root.optString("aiState") == "pending") root.remove("intakeReview")
            persist(context, id, root)
            markChanged(context, id)
            id
        }
    }

    private fun org.json.JSONArray.joinUserText(start: Int) = (start until length()).joinToString("\n") { getJSONObject(it).getString("text") }

    internal suspend fun confirmationDeadline(context: Context, id: String): Long? = withContext(Dispatchers.IO) {
        mutex.withLock { metadata(context, id)?.optJSONObject("operationConfirmation")?.optLong("expiresAt") }
    }

    internal suspend fun pendingAuthorization(context: Context, expected: CardRecord): JSONObject? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = metadata(context, expected.id) ?: return@withLock null
            if (root.optInt("revision") != expected.revision || root.optString("aiState") != "pending" || root.optBoolean("archived")) return@withLock null
            root.optJSONObject("operationConfirmation")?.let { JSONObject(it.toString()) }
        }
    }

    internal suspend fun resolveAuthorization(context: Context, expected: CardRecord, approve: Boolean): CardRecord = withContext(Dispatchers.IO) {
        mutex.withLock {
            val root = checkNotNull(metadata(context, expected.id))
            check(root.optInt("revision") == expected.revision && root.optString("aiState") == "pending" && !root.optBoolean("archived")) { "授权会话已变化" }
            val pending = checkNotNull(root.optJSONObject("operationConfirmation"))
            check(pending.optString("session") == confirmationSession && pending.optLong("expiresAt") > System.currentTimeMillis()) { "授权已失效" }
            if (approve) {
                root.put("text", pending.getString("source"))
                pending.put("approved", true)
            } else {
                root.remove("operationConfirmation")
                root.put("confirmationSession", confirmationSession)
            }
            root.put("revision", expected.revision + 1)
            persist(context, expected.id, root)
            markChanged(context, expected.id)
            checkNotNull(read(context, expected.id))
        }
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
            val saved = root?.optJSONArray("agentMessages")
            val messages = org.json.JSONArray((saved ?: root?.optJSONArray("conversationHistory"))?.toString() ?: "[]")
            val turns = root?.optJSONArray("conversationTurns")
            val consumed = if (saved == null) 0 else root.optInt("agentTurnCount", 0)
            if (turns == null) {
                if (consumed == 0) messages.put(JSONObject().put("role", "user").put("content", record.text))
            } else for (index in consumed until turns.length()) {
                val turn = turns.getJSONObject(index)
                if (turn.optString("replyTo").isNotBlank() &&
                    messages.optJSONObject(messages.length() - 1)?.optString("content") != turn.getString("replyTo"))
                    messages.put(JSONObject().put("role", "assistant").put("content", turn.getString("replyTo")))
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
                for (index in 0 until turns.length()) put(turns.getJSONObject(index))
            }.toString()
        }
    }

}
