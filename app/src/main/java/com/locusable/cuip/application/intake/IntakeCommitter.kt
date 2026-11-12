package com.locusable.cuip.application.intake

import android.content.Context
import com.locusable.cuip.R
import com.locusable.cuip.agent.IntakeReview
import com.locusable.cuip.appText
import com.locusable.cuip.application.conversation.ConversationCoordinator
import com.locusable.cuip.application.conversation.ConversationCoordinator.confirmationSession
import com.locusable.cuip.application.conversation.ConversationCoordinator.notifyOperation
import com.locusable.cuip.data.CardRepository.save
import com.locusable.cuip.data.CardRepository.update
import com.locusable.cuip.data.RecordStorage.database
import com.locusable.cuip.data.RecordStorage.entry
import com.locusable.cuip.data.RecordStorage.get
import com.locusable.cuip.data.RecordStorage.markChanged
import com.locusable.cuip.data.RecordStorage.metadata
import com.locusable.cuip.data.RecordStorage.mutex
import com.locusable.cuip.data.RecordStorage.persist
import com.locusable.cuip.data.RecordStorage.read
import com.locusable.cuip.data.RecordStorage.readCards
import com.locusable.cuip.data.RecordStorage.sourceId
import com.locusable.cuip.domain.card.CardPatchApplier
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.card.resolvedRecordColor
import com.locusable.cuip.domain.memory.CardMemory
import com.locusable.cuip.reminders.ReminderManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal object IntakeCommitter {
    internal suspend fun commitIntake(context: Context, expected: CardRecord, drafts: List<JSONObject>, publishResult: Boolean = true, observations: List<String> = emptyList()): Boolean = withContext(Dispatchers.IO) {
        require(drafts.isNotEmpty())
        drafts.forEach { com.locusable.cuip.agent.SourceEvidence.validate(it, expected.text) }
        val needsConfirmation = drafts.any { it.optString("aiState") in setOf("needs_confirmation", "error") }
        if (needsConfirmation) require(drafts.size == 1 && drafts.single().getString("category") == "note" &&
            drafts.single().optLong("reminderAt") == 0L && drafts.single().optString("reminderState") == "none")
        mutex.withLock {
            val current = read(context, expected.id) ?: return@withLock false
            if (current.archived || current.revision != expected.revision || current.aiState != "pending") return@withLock false
            if (drafts.size == 1 && drafts.single().optBoolean("cancelIntake")) {
                val root = metadata(context, expected.id) ?: return@withLock false
                root.remove("operationConfirmation")
                root.remove("proposedDrafts")
                root.remove("intakeReview")
                root.put("aiState", "ready").put("archived", true).put("vectorEligible", false)
                    .put("conversationOnly", true).put("authorizationCancelled", true)
                    .put("revision", current.revision + 1)
                root.put("executionResult", appText(R.string.operation_cancelled))
                persist(context, expected.id, root)
                if (publishResult) notifyOperation(context, root, appText(R.string.operation_cancelled))
                markChanged(context, expected.id)
                return@withLock true
            }
            require(drafts.none { it.has("conversationReply") }) { "不允许无卡片依据的自由回复" }
            if (drafts.size == 1 && (drafts.single().optBoolean("acknowledge") || drafts.single().has("queryCards"))) {
                val root = metadata(context, expected.id) ?: return@withLock false
                check(!root.has("operationConfirmation"))
                val draft = drafts.single()
                val reply = if (draft.optBoolean("acknowledge")) {
                    appText(R.string.card_task_acknowledged)
                } else {
                    val references = draft.getJSONArray("queryCards")
                    require(references.length() in 0..5)
                    val records = (0 until references.length()).map { index ->
                        val reference = references.getJSONObject(index)
                        val card = checkNotNull(read(context, reference.getString("id")))
                        check(!card.archived && card.intakeComplete && card.revision == reference.getInt("revision")) { "查询卡片已变化，请重试" }
                        card
                    }
                    if (records.isEmpty()) appText(R.string.card_query_empty)
                    else draft.optString("answer").trim().ifBlank { records.joinToString("\n\n") { CardQueryResult.describe(it) } }
                }
                root.remove("intakeReview")
                root.put("aiState", "ready").put("archived", true).put("vectorEligible", false)
                    .put("conversationOnly", true).put("revision", current.revision + 1)
                root.put("executionResult", (observations + reply).distinct().joinToString("\n\n"))
                persist(context, expected.id, root)
                if (publishResult) notifyOperation(context, root, reply)
                markChanged(context, expected.id)
                return@withLock true
            }
            for (draft in drafts) {
                val reference = draft.optJSONObject("memoryReference") ?: continue
                val memory = read(context, reference.getString("id"))
                check(memory != null && !memory.archived && memory.intakeComplete && memory.revision == reference.getInt("revision")) {
                    "引用的历史卡片已变化，原文已保留，请重试录入"
                }
            }
            val manual = metadata(context, expected.id)?.optBoolean("manualOperation") == true
            require(manual || drafts.size <= 12)
            if (!needsConfirmation && drafts.any { it.optString("operation", "create") != "create" }) {
                val memories = drafts.mapNotNull { it.optJSONObject("memoryReference") }.associate { reference ->
                    val record = checkNotNull(read(context, reference.getString("id")))
                    record.id to CardMemory(record.id, record.revision, record.text, record.category, record.createdAt,
                        record.items.map { it.name }, record.ledgerEntry?.people.orEmpty(), record.ledgerEntry?.items.orEmpty(), record.measurementEntry,
                        reminderAt = record.reminderAt, reminderState = record.reminderState, reminderText = record.reminderText, zoneId = record.zoneId, ledger = record.ledgerEntry)
                }
                IntakeReview.validate(expected.text, drafts, memories, if (manual) drafts.size else 12)
            }
            val root = metadata(context, expected.id) ?: return@withLock false
            val priorObservations = root.optJSONArray("agentObservations") ?: JSONArray()
            val allObservations = ((0 until priorObservations.length()).map { priorObservations.getString(it) } + observations).distinct()
            root.put("agentObservations", JSONArray(allObservations))
            val operations = drafts.filter { it.optString("operation", "create") != "create" }
            val futureReminders = operations.filter { it.optString("operation") in setOf("complete", "archive") }
                .mapNotNull { read(context, it.getJSONObject("memoryReference").getString("id")) }
                .filter { it.reminderState == "scheduled" && (it.reminderAt ?: 0) > System.currentTimeMillis() }
            val fingerprint = IntakeReview.fingerprint(drafts)
            val confirmation = root.optJSONObject("operationConfirmation")
            val approved = confirmation?.optBoolean("approved") == true && confirmation.optString("session") == confirmationSession &&
                confirmation.optLong("expiresAt") > System.currentTimeMillis() &&
                confirmation.optString("fingerprint") == fingerprint
            if (!needsConfirmation && (confirmation != null || operations.size > 1 || futureReminders.isNotEmpty()) && !approved) {
                if (root.optString("confirmationSession") != confirmationSession) {
                    root.remove("operationConfirmation")
                    root.remove("intakeReview")
                    root.put("aiState", "ready").put("archived", true).put("revision", current.revision + 1)
                    persist(context, expected.id, root)
                    markChanged(context, expected.id)
                    return@withLock true
                }
                val descriptions = operations.map { draft ->
                    val target = checkNotNull(read(context, draft.getJSONObject("memoryReference").getString("id")))
                    val verb = appText(when (draft.getString("operation")) { "archive" -> R.string.archive; "complete" -> R.string.operation_complete; else -> R.string.operation_update })
                    val patch = draft.getJSONObject("patch")
                    val changes = if (draft.getString("operation") == "update") {
                        val snapshot = JSONObject(checkNotNull(entry(checkNotNull(metadata(context, target.id)), target.id)).toString())
                        CardPatchApplier.apply(snapshot, patch).joinToString("\n") { OperationFeedback.describe(it, applied = false) }
                    } else ""
                    listOf("$verb「${target.reminderTitle.ifBlank { target.text }.take(60)}」", changes).filter { it.isNotBlank() }.joinToString("\n")
                }.joinToString("\n\n")
                val names = operations.map { draft -> appText(when (draft.getString("operation")) {
                    "archive" -> R.string.archive
                    "complete" -> R.string.operation_complete
                    else -> R.string.operation_update
                }) }.distinct().joinToString(" / ")
                val warning = if (futureReminders.isEmpty()) "" else "\n" + appText(R.string.operation_reminders, futureReminders.size)
                root.put("operationConfirmation", JSONObject().put("drafts", org.json.JSONArray(drafts))
                    .put("source", expected.text).put("fingerprint", fingerprint).put("session", confirmationSession)
                    .put("expiresAt", System.currentTimeMillis() + 300_000).put("approved", false))
                    .put("aiState", "needs_confirmation").put("category", "pending")
                    .put("revision", current.revision + 1)
                    .put("intakeReview", JSONObject().put("question", names).put("details", descriptions + warning))
                val confirmations = linkedMapOf(expected.id to root)
                for (id in database(context).sourceIds()) {
                    if (id == expected.id) continue
                    val previous = metadata(context, id) ?: continue
                    if (!previous.has("operationConfirmation")) continue
                    previous.put("authorizationCancelled", true)
                    previous.remove("operationConfirmation")
                    previous.remove("intakeReview")
                    previous.put("aiState", "ready").put("archived", true)
                        .put("revision", previous.optInt("revision") + 1)
                    confirmations[id] = previous
                }
                database(context).saveAll(confirmations)
                confirmations.keys.forEach { markChanged(context, it) }
                return@withLock true
            }
            root.remove("operationConfirmation")
            val changedRoots = linkedMapOf<String, JSONObject>()
            val changedTargets = mutableListOf<String>()
            val operationResults = mutableListOf<String>()
            if (!needsConfirmation) for (draft in drafts) {
                val operation = draft.optString("operation", "create")
                if (operation == "create") continue
                val targetId = draft.getJSONObject("memoryReference").getString("id")
                check(targetId !in changedTargets) { "同一卡片的操作需要合并后再提交" }
                val targetSource = sourceId(targetId)
                val targetRoot = changedRoots.getOrPut(targetSource) { checkNotNull(metadata(context, targetId)) }
                val target = checkNotNull(entry(targetRoot, targetId))
                when (operation) {
                    "update" -> {
                        val patch = draft.getJSONObject("patch")
                        operationResults += OperationFeedback.describeAll(CardPatchApplier.apply(target, patch))
                    }
                    "complete" -> target.put("reminderState", "completed").put("reminderAt", 0).put("archived", true)
                    "archive" -> target.put("archived", true)
                    else -> error("未知卡片操作")
                }
                target.put("revision", target.optInt("revision") + 1)
                if (target !== targetRoot) targetRoot.put("revision", targetRoot.optInt("revision") + 1)
                changedTargets.add(targetId)
            }
            val cards = drafts.mapIndexed { index, draft ->
                JSONObject(draft.toString()).put("id", if (drafts.size == 1) expected.id else "${expected.id}-c$index")
                    .put("zoneId", expected.zoneId).put("revision", 0).put("aiState", if (needsConfirmation) "needs_confirmation" else "ready")
                    .put("archived", draft.optString("operation", "create") != "create").put("automaticColor", root.optBoolean("automaticColor", true))
                    .put("colorIndex", if (!root.optBoolean("automaticColor", true)) current.colorIndex else resolvedRecordColor(0, draft.optString("category", "note")))
            }
            if (cards.size == 1) {
                val card = cards.single()
                card.keys().forEach { key -> if (key !in setOf("id", "revision", "text")) root.put(key, card.get(key)) }
            } else root.put("cards", org.json.JSONArray(cards)).put("category", "note")
            root.put("aiState", if (needsConfirmation) drafts.single().getString("aiState") else "ready").put("aiError", if (cards.size == 1) cards.single().optString("aiError") else "").put("revision", current.revision + 1)
                .put("schemaVersion", 2).put("intakeVersion", 2).put("vectorEligible", !needsConfirmation)
            cards.forEach { it.put("vectorEligible", !needsConfirmation) }
            if (!manual && !needsConfirmation) {
                operationResults += operations.filter { it.getString("operation") != "update" }.map {
                    appText(if (it.getString("operation") == "archive") R.string.operation_archived else R.string.operation_completed)
                }.distinct()
                operationResults += cards.filter { it.optString("operation", "create") == "create" }.map { card ->
                    val text = card.optString("reminderText").ifBlank {
                        card.optString("noteText").ifBlank { card.optString("text") }
                    }
                    appText(R.string.saved_card_result, text.take(text.offsetByCodePoints(0, minOf(100, text.codePointCount(0, text.length)))))
                }
                root.put("executionResult", (allObservations + operationResults).distinct().joinToString("\n"))
            }
            changedRoots[expected.id] = root
            database(context).saveAll(changedRoots)
            changedTargets.forEach { id ->
                markChanged(context, id)
                read(context, id)?.let { ReminderManager.schedule(context, it) }
            }
            if (publishResult && !manual && !needsConfirmation) notifyOperation(context, root, root.optString("executionResult"))
            markChanged(context, expected.id)
            readCards(context, expected.id).forEach { ReminderManager.schedule(context, it) }
            true
        }
    }

    internal suspend fun requestArchive(context: Context, records: List<CardRecord>, session: String = confirmationSession) = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
        require(records.isNotEmpty())
        if (session != confirmationSession) return@withContext
        val fragments = records.map { appText(R.string.archive) + "「" + it.reminderTitle.ifBlank { it.text } + "」\n" }
        val source = fragments.joinToString("").trimEnd()
        val id = checkNotNull(save(context, floatArrayOf(0f), source))
        update(context, id) { it.put("aiState", "pending").put("manualOperation", true).put("confirmationSession", session) }
        val record = checkNotNull(get(context, id))
        var offset = 0
        val drafts = records.mapIndexed { index, target ->
            val text = if (index == records.lastIndex) fragments[index].trimEnd() else fragments[index]
            JSONObject().put("text", text).put("category", "note").put("operation", "archive").put("patch", JSONObject())
                .put("sourceStart", offset).put("sourceEnd", offset + text.length)
                .put("memoryReference", JSONObject().put("id", target.id).put("revision", target.revision))
                .also { offset += text.length }
        }
        try {
            check(commitIntake(context, record, drafts)) { appText(R.string.operation_changed) }
        } catch (error: Exception) {
            update(context, id) { it.put("aiState", "ready").put("archived", true).remove("operationConfirmation") }
            throw error
        }
    }

}
