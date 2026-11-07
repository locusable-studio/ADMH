package com.locusable.cuip.speech

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.json.JSONObject
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.locusable.cuip.reminders.ReminderManager

data class ItemLocation(val name: String, val location: String, val archived: Boolean = false, val symbol: String = "inventory_2")

data class SavedRecording(val id: String, val audio: File, val text: String, val createdAt: Long, val durationMillis: Int = 0, val category: String = "note", val aiState: String = "ready", val reminderText: String = "", val reminderAt: Long? = null, val reminderState: String = "none", val revision: Int = 0, val zoneId: String = java.time.ZoneId.systemDefault().id, val aiError: String = "", val items: List<ItemLocation> = emptyList(), val archived: Boolean = false, val colorIndex: Int = 0) {
    val displayText: String get() = text.ifBlank { "语音已保存，暂无识别文本" }
    val timeLabel: String get() = java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
}

object RecordingStore {
    private val mutex = Mutex()
    private data class Snapshot(val directory: String, val revision: Long, val records: List<SavedRecording>)
    @Volatile private var snapshot: Snapshot? = null

    fun cachedList(context: Context): List<SavedRecording>? = snapshot?.takeIf {
        it.directory == File(context.filesDir, "recordings").absolutePath && it.revision == changes.value
    }?.records
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private fun directory(context: Context) = File(context.filesDir, "recordings").apply { mkdirs() }

    suspend fun save(context: Context, samples: FloatArray, text: String, stableId: String? = null): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
        if (!hasTranscriptContent(text)) return@withLock null
        require(samples.isNotEmpty()) { "录音为空" }
        val id = stableId ?: "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        require(validId(id))
        if (read(context, id) != null) return@withLock id
        val buffer = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put("RIFF".toByteArray()).putInt(36 + samples.size * 2)
        buffer.put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
        buffer.putInt(16000).putInt(32000).putShort(2).putShort(16)
        buffer.put("data".toByteArray()).putInt(samples.size * 2)
        samples.forEach { buffer.putShort((it * 32768f).toInt().coerceIn(-32768, 32767).toShort()) }
        write(File(directory(context), "$id.wav"), buffer.array())
        try {
            saveText(context, id, text.trim())
        } catch (error: Throwable) {
            File(directory(context), "$id.wav").delete()
            throw error
        }
        id
        }
    }

    private suspend fun saveText(context: Context, id: String, text: String) = withContext(Dispatchers.IO) {
        val audio = File(directory(context), "$id.wav")
        check(audio.isFile) { "录音文件不存在" }
        val aiReady = com.locusable.cuip.ai.AiSettings.ready(context)
        val record = JSONObject().put("id", id).put("text", text).put("audio", audio.name)
            .put("createdAt", id.substringBefore('-').toLong())
            .put("durationMillis", (audio.length() - 44).coerceAtLeast(0) / 32)
            .put("schemaVersion", 1).put("category", if (aiReady) "pending" else "note").put("aiState", if (aiReady) "pending" else "ready")
            .put("revision", 0).put("zoneId", java.time.ZoneId.systemDefault().id)
        write(File(directory(context), "$id.json"), record.toString().toByteArray(Charsets.UTF_8))
        changes.update { it + 1 }
    }

suspend fun list(context: Context): List<SavedRecording> = withContext(Dispatchers.IO) {
    mutex.withLock {
        cachedList(context) ?: directory(context).listFiles().orEmpty().filter { it.extension == "wav" }
            .sortedByDescending { it.name }.mapNotNull { read(context, it.nameWithoutExtension) }.also {
                snapshot = Snapshot(directory(context).absolutePath, changes.value, it)
            }
    }
}

suspend fun get(context: Context, id: String): SavedRecording? = withContext(Dispatchers.IO) {
    mutex.withLock { if (validId(id)) read(context, id) else null }
}

private fun read(context: Context, id: String): SavedRecording? {
    val audio = File(directory(context), "$id.wav")
    if (!audio.isFile) return null
    val metadata = File(directory(context), "$id.json")
    val record = if (metadata.exists()) runCatching { JSONObject(String(AtomicFile(metadata).readFully(), Charsets.UTF_8)) }.getOrNull() else null
    val legacy = File(directory(context), "$id.txt")
    val text = record?.optString("text") ?: if (legacy.exists()) legacy.readText() else ""
    if (text.isBlank()) return null
    return SavedRecording(id, audio, text, id.substringBefore('-').toLongOrNull() ?: audio.lastModified(),
        ((audio.length() - 44).coerceAtLeast(0) / 32).toInt(),
        record?.optString("category", "note") ?: "note", record?.optString("aiState", "ready") ?: "ready",
        record?.optString("reminderText", "") ?: "", record?.optLong("reminderAt", 0)?.takeIf { it > 0 },
        record?.optString("reminderState", "none") ?: "none", record?.optInt("revision", 0) ?: 0,
        record?.optString("zoneId", java.time.ZoneId.systemDefault().id) ?: java.time.ZoneId.systemDefault().id,
        record?.optString("aiError", "") ?: "", readItems(record), record?.optBoolean("archived", false) ?: false, (record?.optInt("colorIndex", 0) ?: 0).takeIf { it in 0..7 } ?: 0)
}

private fun readItems(record: JSONObject?): List<ItemLocation> {
    val array = record?.optJSONArray("items") ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
        val item = array.optJSONObject(index) ?: return@mapNotNull null
        val name = item.optString("name").trim()
        if (name.isBlank()) null else ItemLocation(name, item.optString("location").trim(), item.optBoolean("archived", false), item.optString("symbol", "inventory_2"))
    }
}

suspend fun setColor(context: Context, id: String, colorIndex: Int): Boolean = withContext(Dispatchers.IO) {
    require(colorIndex in 0..7)
    mutex.withLock {
        if (!validId(id)) return@withLock false
        val current = read(context, id) ?: return@withLock false
        val file = File(directory(context), "$id.json")
        val json = if (file.exists()) JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8)) else
            JSONObject().put("id", id).put("text", current.text).put("createdAt", current.createdAt)
        json.put("colorIndex", colorIndex)
        write(file, json.toString().toByteArray(Charsets.UTF_8))
        changes.update { it + 1 }
        true
    }
}

suspend fun update(context: Context, id: String, expectedRevision: Int? = null, transform: (JSONObject) -> Unit): Boolean = withContext(Dispatchers.IO) {
    mutex.withLock {
        if (!validId(id)) return@withLock false
        val current = read(context, id) ?: return@withLock false
        if (expectedRevision != null && current.revision != expectedRevision) return@withLock false
        val file = File(directory(context), "$id.json")
        val json = if (file.exists()) JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8)) else
            JSONObject().put("id", id).put("text", current.text).put("createdAt", current.createdAt)
        transform(json)
        json.put("revision", current.revision + 1).put("schemaVersion", 1)
        write(file, json.toString().toByteArray(Charsets.UTF_8))
        changes.update { it + 1 }
        read(context, id)?.let { ReminderManager.schedule(context, it) }
        true
    }
}

suspend fun reconcileReminder(context: Context, id: String) = withContext(Dispatchers.IO) {
    mutex.withLock { if (validId(id)) read(context, id)?.let { ReminderManager.schedule(context, it) } }
}

suspend fun deliverReminder(context: Context, id: String, expectedAt: Long) = withContext(Dispatchers.IO) {
    mutex.withLock {
        if (!validId(id)) return@withLock
        val record = read(context, id) ?: return@withLock
        if (record.archived || record.category != "todo" || record.reminderState != "scheduled" || record.reminderAt != expectedAt || expectedAt > System.currentTimeMillis() + 1000) return@withLock
        if (!ReminderManager.notify(context, record)) return@withLock
        val file = File(directory(context), "$id.json")
        val json = JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8))
            .put("reminderState", "delivered").put("archived", true).put("revision", record.revision + 1)
        write(file, json.toString().toByteArray(Charsets.UTF_8))
        changes.update { it + 1 }
    }
}

suspend fun archive(context: Context, id: String, itemName: String? = null, location: String? = null) {
    update(context, id) { json ->
        val items = json.optJSONArray("items")
        if (itemName == null) json.put("archived", true)
        if (items != null) {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                if (itemName == null || (item.optString("name").trim() == itemName.trim() &&
                    item.optString("location").trim() == location?.trim())) item.put("archived", true)
            }
            if (items.length() > 0 && (0 until items.length()).all { items.getJSONObject(it).optBoolean("archived") })
                json.put("archived", true)
        }
    }
}

suspend fun delete(context: Context, id: String) = withContext(Dispatchers.IO) {
    require(validId(id))
    mutex.withLock {
        ReminderManager.cancel(context, id)
        androidx.work.WorkManager.getInstance(context).cancelUniqueWork("analyze-$id")
        try {
            for (extension in listOf("wav", "json", "txt", "vector", "vector.bak", "vector.new")) {
                val file = File(directory(context), "$id.$extension")
                check(!file.exists() || file.delete()) { "删除失败" }
            }
        } finally { changes.update { it + 1 } }
    }
}

internal suspend fun saveVector(context: Context, expected: SavedRecording, vector: FloatArray): Boolean = withContext(Dispatchers.IO) {
    mutex.withLock {
        if (!validId(expected.id)) return@withLock false
        val current = read(context, expected.id) ?: return@withLock false
        if (ContentVectors.fingerprint(current) != ContentVectors.fingerprint(expected)) return@withLock false
        write(File(directory(context), "${expected.id}.vector"), ContentVectors.serialize(current, vector))
        true
    }
}

private fun validId(id: String) = id.matches(Regex("[0-9]+-[a-fA-F0-9-]+"))

    private fun write(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
    }
}
