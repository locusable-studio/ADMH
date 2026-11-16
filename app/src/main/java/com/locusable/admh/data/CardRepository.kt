package com.locusable.admh.data

import android.content.Context
import com.locusable.admh.data.RecordStorage.database
import com.locusable.admh.data.RecordStorage.directory
import com.locusable.admh.data.RecordStorage.entry
import com.locusable.admh.data.RecordStorage.markChanged
import com.locusable.admh.data.RecordStorage.metadata
import com.locusable.admh.data.RecordStorage.mutex
import com.locusable.admh.data.RecordStorage.persist
import com.locusable.admh.data.RecordStorage.read
import com.locusable.admh.data.RecordStorage.readCards
import com.locusable.admh.data.RecordStorage.sourceId
import com.locusable.admh.data.RecordStorage.validId
import com.locusable.admh.data.RecordStorage.write
import com.locusable.admh.data.index.ContentVectors
import com.locusable.admh.domain.authorization.ConfirmationSession
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.conversation.ConversationLimit
import com.locusable.admh.domain.card.RECORD_COLOR_COUNT
import com.locusable.admh.domain.card.resolvedRecordColor
import com.locusable.admh.domain.text.hasTranscriptContent
import com.locusable.admh.reminders.ReminderManager
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object CardRepository {
    val changes get() = RecordStorage.changes
    fun cachedList(context: Context) = RecordStorage.cachedList(context)
    suspend fun list(context: Context) = RecordStorage.list(context)
    suspend fun get(context: Context, id: String) = RecordStorage.get(context, id)

    internal suspend fun indexedSearch(context: Context, query: String, excludeId: String, after: Long = 0, before: Long = Long.MAX_VALUE): Pair<List<IndexedContent>, List<IndexedContent>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            refreshIndex(context)
            ContentIndex.keywordResults(context, query, excludeId, after, before) to ContentIndex.vectorDocuments(context, excludeId, after, before)
        }
    }

    internal suspend fun pendingVectors(context: Context): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        mutex.withLock { refreshIndex(context); ContentIndex.pending(context) }
    }

    private fun refreshIndex(context: Context): IndexProgress {
        database(context)
        return ContentIndex.refresh(context) { readCards(context, it) }
    }

    internal suspend fun indexProgress(context: Context): IndexProgress = withContext(Dispatchers.IO) {
        mutex.withLock { refreshIndex(context) }
    }

    suspend fun save(context: Context, samples: FloatArray, text: String, stableId: String? = null, aiReady: Boolean = true, conversationHistory: String? = null, harness: Boolean = false): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
        if (!hasTranscriptContent(text)) return@withLock null
        require(samples.isNotEmpty()) { "录音为空" }
        val id = stableId ?: "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        require(validId(id))
        if (read(context, id) != null) return@withLock id
        if (!harness) ConversationLimit.requireRoom(ConversationLimit.userTurns(conversationHistory?.let { org.json.JSONArray(it) }))
        saveText(context, id, text.trim(), samples.size / 16, aiReady, conversationHistory, harness)
        id
        }
    }

    private suspend fun saveText(context: Context, id: String, text: String, durationMillis: Int, aiReady: Boolean, conversationHistory: String?, harness: Boolean) = withContext(Dispatchers.IO) {
        val record = JSONObject().put("id", id).put("text", text)
            .put("createdAt", id.substringBefore('-').toLong())
            .put("durationMillis", durationMillis)
            .put("schemaVersion", 1).put("confirmationSession", ConfirmationSession.current).put("vectorEligible", true).put("category", "pending").put("aiState", if (aiReady) "pending" else "awaiting_model")
            .put("colorIndex", 6).put("automaticColor", true).put("revision", 0).put("zoneId", java.time.ZoneId.systemDefault().id)
        if (harness) record.put("harnessSessionId", com.locusable.admh.data.harness.HarnessStore.sessionLocked(context))
        else if (conversationHistory != null) record.put("conversationHistory", org.json.JSONArray(conversationHistory))
        persist(context, id, record)
        markChanged(context, id)
    }

    suspend fun setColor(context: Context, id: String, colorIndex: Int): Boolean = withContext(Dispatchers.IO) {
        require(colorIndex in 1..RECORD_COLOR_COUNT)
        mutex.withLock {
            if (!validId(id)) return@withLock false
            val current = read(context, id) ?: return@withLock false
            val root = metadata(context, id) ?: JSONObject().put("id", id).put("text", current.text).put("createdAt", current.createdAt)
            val json = entry(root, id) ?: return@withLock false
            json.put("colorIndex", colorIndex).put("automaticColor", false)
            if (json === root) root.optJSONArray("cards")?.let { cards ->
                for (index in 0 until cards.length()) cards.getJSONObject(index).takeUnless { it.optBoolean("deleted") }
                    ?.put("colorIndex", colorIndex)?.put("automaticColor", false)
            }
            persist(context, sourceId(id), root)
            markChanged(context, id)
            true
        }
    }

    suspend fun update(context: Context, id: String, expectedRevision: Int? = null, transform: (JSONObject) -> Unit): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!validId(id)) return@withLock false
            val current = read(context, id) ?: return@withLock false
            if (expectedRevision != null && current.revision != expectedRevision) return@withLock false
            val root = metadata(context, id) ?: JSONObject().put("id", id).put("text", current.text).put("createdAt", current.createdAt)
            val json = entry(root, id) ?: return@withLock false
            transform(json)
            if (json.optBoolean("automaticColor", false)) json.put("colorIndex", resolvedRecordColor(0, json.optString("category", "note")))
            json.put("revision", current.revision + 1)
            if (json !== root) root.put("revision", root.optInt("revision") + 1)
            persist(context, sourceId(id), root)
            markChanged(context, id)
            (if (sourceId(id) == id) readCards(context, id) else listOfNotNull(read(context, id)))
                .forEach { ReminderManager.schedule(context, it) }
            true
        }
    }

    suspend fun delete(context: Context, id: String) = withContext(Dispatchers.IO) {
        require(validId(id))
        mutex.withLock {
            if (sourceId(id) != id) {
                val root = metadata(context, id) ?: return@withContext
                val card = entry(root, id) ?: return@withContext
                card.keys().asSequence().toList().forEach { card.remove(it) }
                card.put("id", id).put("deleted", true)
                root.put("revision", root.optInt("revision") + 1)
                persist(context, sourceId(id), root)
                ReminderManager.cancel(context, id)
                for (extension in listOf("vector", "vector.bak", "vector.new")) File(directory(context), "$id.$extension").delete()
                markChanged(context, id)
                val cards = root.getJSONArray("cards")
                if ((0 until cards.length()).all { cards.getJSONObject(it).optBoolean("deleted") }) {
                    val source = sourceId(id)
                    database(context).delete(source)
                    File(directory(context), ".conversation-audio/$source").deleteRecursively()
                    for (extension in listOf("wav", "json", "txt", "vector", "vector.bak", "vector.new")) {
                        val file = File(directory(context), "$source.$extension")
                        check(!file.exists() || file.delete()) { "删除失败" }
                    }
                }
                return@withContext
            }
            readCards(context, id).forEach { card ->
                ReminderManager.cancel(context, card.id)
                for (extension in listOf("vector", "vector.bak", "vector.new")) File(directory(context), "${card.id}.$extension").delete()
            }
            ReminderManager.cancel(context, id)
            androidx.work.WorkManager.getInstance(context).cancelUniqueWork("analyze-$id")
            try {
                database(context).delete(id)
                File(directory(context), ".conversation-audio/$id").deleteRecursively()
                for (extension in listOf("wav", "json", "txt", "vector", "vector.bak", "vector.new")) {
                    val file = File(directory(context), "$id.$extension")
                    check(!file.exists() || file.delete()) { "删除失败" }
                }
            } finally { markChanged(context, id) }
        }
    }

    internal suspend fun saveVector(context: Context, expected: CardRecord, vector: FloatArray): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!validId(expected.id)) return@withLock false
            val current = read(context, expected.id) ?: return@withLock false
            if (ContentVectors.fingerprint(current) != ContentVectors.fingerprint(expected)) return@withLock false
            database(context).dirtyVector(sourceId(expected.id))
            write(File(directory(context), "${expected.id}.vector"), ContentVectors.serialize(current, vector))
            true
        }
    }

}
