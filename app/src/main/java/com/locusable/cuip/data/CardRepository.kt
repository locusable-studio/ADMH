package com.locusable.cuip.data

import android.content.Context
import com.locusable.cuip.data.RecordStorage.database
import com.locusable.cuip.data.RecordStorage.directory
import com.locusable.cuip.data.RecordStorage.entry
import com.locusable.cuip.data.RecordStorage.markChanged
import com.locusable.cuip.data.RecordStorage.metadata
import com.locusable.cuip.data.RecordStorage.mutex
import com.locusable.cuip.data.RecordStorage.persist
import com.locusable.cuip.data.RecordStorage.read
import com.locusable.cuip.data.RecordStorage.readCards
import com.locusable.cuip.data.RecordStorage.sourceId
import com.locusable.cuip.data.RecordStorage.validId
import com.locusable.cuip.data.RecordStorage.write
import com.locusable.cuip.data.index.ContentVectors
import com.locusable.cuip.domain.authorization.ConfirmationSession
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.domain.conversation.ConversationLimit
import com.locusable.cuip.domain.card.RECORD_COLOR_COUNT
import com.locusable.cuip.domain.card.resolvedRecordColor
import com.locusable.cuip.domain.text.hasTranscriptContent
import com.locusable.cuip.reminders.ReminderManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    internal suspend fun indexedSearch(context: Context, query: String, excludeId: String): Pair<List<IndexedContent>, List<IndexedContent>> = withContext(Dispatchers.IO) {
        mutex.withLock {
            refreshIndex(context)
            ContentIndex.keywordResults(context, query, excludeId) to ContentIndex.vectorDocuments(context, excludeId)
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

    suspend fun save(context: Context, samples: FloatArray, text: String, stableId: String? = null, aiReady: Boolean = true, conversationHistory: String? = null): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
        if (!hasTranscriptContent(text)) return@withLock null
        require(samples.isNotEmpty()) { "录音为空" }
        val id = stableId ?: "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        require(validId(id))
        if (read(context, id) != null) return@withLock id
        ConversationLimit.requireRoom(ConversationLimit.userTurns(conversationHistory?.let { org.json.JSONArray(it) }))
        val buffer = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + samples.size * 2)
        buffer.put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        buffer.putInt(16000).putInt(32000).putShort(2).putShort(16)
        buffer.put("data".toByteArray()).putInt(samples.size * 2)
        samples.forEach { buffer.putShort((it * 32768f).toInt().coerceIn(-32768, 32767).toShort()) }
        write(File(directory(context), "$id.wav"), buffer.array())
        try {
            saveText(context, id, text.trim(), aiReady, conversationHistory)
        } catch (error: Throwable) {
            File(directory(context), "$id.wav").delete()
            throw error
        }
        id
        }
    }

    private suspend fun saveText(context: Context, id: String, text: String, aiReady: Boolean, conversationHistory: String?) = withContext(Dispatchers.IO) {
        val audio = File(directory(context), "$id.wav")
        check(audio.isFile) { "录音文件不存在" }
        val record = JSONObject().put("id", id).put("text", text).put("audio", audio.name)
            .put("createdAt", id.substringBefore('-').toLong())
            .put("durationMillis", (audio.length() - 44).coerceAtLeast(0) / 32)
            .put("schemaVersion", 1).put("confirmationSession", ConfirmationSession.current).put("vectorEligible", true).put("category", "pending").put("aiState", if (aiReady) "pending" else "awaiting_model")
            .put("colorIndex", 6).put("automaticColor", true).put("revision", 0).put("zoneId", java.time.ZoneId.systemDefault().id)
        if (conversationHistory != null) record.put("conversationHistory", org.json.JSONArray(conversationHistory))
        persist(context, id, record)
        markChanged(context, id)
    }

    suspend fun exportAll(context: Context, output: java.io.OutputStream, onProgress: suspend (Int, Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
        val ids = mutex.withLock { database(context).sourceIds().sorted() }
        var count = 0
        onProgress(0, ids.size)
        java.util.zip.ZipOutputStream(output).use { zip ->
            for ((index, id) in ids.withIndex()) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val snapshot = mutex.withLock {
                    val record = read(context, id) ?: return@withLock null
                    val json = metadata(context, id) ?: return@withLock null
                    json.put("audio", "$id.wav").put("durationMillis", record.durationMillis)
                    json.remove("conversationAudio")
                    Triple(record, json.toString(2).toByteArray(Charsets.UTF_8), record.audio.inputStream())
                }
                if (snapshot == null) { onProgress(index + 1, ids.size); continue }
                val (record, metadata, audio) = snapshot
                audio.use {
                    zip.putNextEntry(java.util.zip.ZipEntry("$id.json"))
                    zip.write(metadata)
                    zip.closeEntry()
                    val textName = if (record.archived) "${id}_achived.txt" else "$id.txt"
                    zip.putNextEntry(java.util.zip.ZipEntry(textName))
                    zip.write(record.text.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                    zip.putNextEntry(java.util.zip.ZipEntry("$id.wav"))
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val size = it.read(buffer)
                        if (size < 0) break
                        zip.write(buffer, 0, size)
                    }
                    zip.closeEntry()
                }
                count++
                onProgress(index + 1, ids.size)
            }
        }
        count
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

    suspend fun archive(context: Context, id: String) {
        update(context, id) { json ->
            fun archiveEntry(value: JSONObject) {
                value.put("archived", true)
                value.optJSONArray("items")?.let { items ->
                    for (index in 0 until items.length()) items.getJSONObject(index).put("archived", true)
                }
            }
            archiveEntry(json)
            json.optJSONArray("cards")?.let { cards ->
                for (index in 0 until cards.length()) cards.getJSONObject(index).takeUnless { it.optBoolean("deleted") }?.let {
                    archiveEntry(it)
                    it.put("revision", it.optInt("revision") + 1)
                }
            }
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
