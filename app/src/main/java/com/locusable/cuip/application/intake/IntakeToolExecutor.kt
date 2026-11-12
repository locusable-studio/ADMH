package com.locusable.cuip.application.intake

import android.content.Context
import com.locusable.cuip.R
import com.locusable.cuip.agent.AgentToolResult
import com.locusable.cuip.appText
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.data.RecordStorage
import com.locusable.cuip.domain.card.CardRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class IntakeToolExecutor(
    private val context: Context,
    initial: CardRecord,
    private val persist: suspend (CardRecord, List<JSONObject>, List<String>) -> Boolean = { record, drafts, observations ->
        IntakeCommitter.commitIntake(context, record, drafts, publishResult = false, observations = observations)
    },
) {

    var record: CardRecord = initial
        private set
    var committed = false
        private set
    private var paused = false
    private var settled = false
    private val results = linkedSetOf<String>()
    private val queryResults = linkedSetOf<String>()

    suspend fun execute(drafts: List<JSONObject>): AgentToolResult {
        val references = drafts.singleOrNull()?.optJSONArray("queryCards")
        if (references != null) return withContext(Dispatchers.IO) {
            RecordStorage.mutex.withLock {
                val cards = (0 until references.length()).map { index ->
                    val ref = references.getJSONObject(index)
                    val card = checkNotNull(RecordStorage.read(context, ref.getString("id")))
                    check(!card.archived && card.intakeComplete && card.revision == ref.getInt("revision")) { "查询目标已变化，请重新检索" }
                    card
                }
                val message = if (cards.isEmpty()) appText(R.string.card_query_empty) else drafts.single().optString("answer").trim().ifBlank { cards.joinToString("\n\n", transform = CardQueryResult::describe) }
                queryResults.add(message)
                AgentToolResult(JSONObject().put("status", "observed").put("message", message)
                    .put("cards", JSONArray(cards.map { card -> JSONObject().put("id", card.id).put("revision", card.revision)
                        .put("category", card.category).put("content", CardQueryResult.describe(card)) })))
            }
        }
        check(!committed) { "本轮写入已经执行，不能重复执行" }
        commit(drafts)
        return AgentToolResult(JSONObject().put("status", if (paused) "awaiting_user" else "committed")
            .put("message", results.joinToString("\n")), concluded = paused, committed = committed)
    }

    private suspend fun commit(drafts: List<JSONObject>) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            try {
                if (!persist(record, drafts, queryResults.toList()))
                    throw CancellationException("会话版本已变化，停止旧任务")
            } finally {
                RecordStorage.mutex.withLock {
                    val current = RecordStorage.read(context, record.id)
                    val root = RecordStorage.metadata(context, record.id)
                    if (current != null && root != null && current.revision == record.revision + 1) {
                        record = current
                        paused = current.aiState != "ready" || root.optBoolean("authorizationCancelled")
                        committed = current.intakeComplete && !root.optBoolean("authorizationCancelled")
                        root.optString("executionResult").takeIf { it.isNotBlank() }?.let {
                            results.add(it)
                            queryResults.clear()
                        }
                    }
                }
            }
        }
    }

    suspend fun settle(drafts: List<JSONObject>) {
        if (settled || paused) return
        if (!committed) commit(drafts)
        else drafts.singleOrNull()?.optJSONObject("intakeReview")?.optString("question")
            ?.takeIf { it.isNotBlank() }?.let(results::add)
        settled = true
    }

    suspend fun publish() {
        val message = (results.toList() + queryResults.toList()).distinct().joinToString("\n\n")
        if (message.isNotBlank() && (committed || settled))
            ConversationCoordinator.publishExecution(context, record, message)
    }
}
