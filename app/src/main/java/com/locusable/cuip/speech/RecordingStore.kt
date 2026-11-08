package com.locusable.cuip.speech

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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

internal fun resolvedRecordColor(index: Int, category: String): Int = index.takeIf { it in 1..com.locusable.cuip.recordColorNames.size } ?: when (category) { "todo" -> 2; "item" -> 4; "ledger" -> 3; "measurement" -> 8; else -> 6 }

data class ItemLocation(val name: String, val location: String, val archived: Boolean = false, val symbol: String = "inventory_2")

data class SavedRecording(val id: String, val audio: File, val text: String, val createdAt: Long, val durationMillis: Int = 0, val category: String = "note", val aiState: String = "ready", val reminderText: String = "", val reminderAt: Long? = null, val reminderState: String = "none", val revision: Int = 0, val zoneId: String = java.time.ZoneId.systemDefault().id, val aiError: String = "", val items: List<ItemLocation> = emptyList(), val archived: Boolean = false, val colorIndex: Int = 6, val ledgerEntry: LedgerEntry? = null, val measurementEntry: MeasurementEntry? = null) {
    val displayText: String get() = text.ifBlank { "语音已保存，暂无识别文本" }
    val timeLabel: String get() = java.time.Instant.ofEpochMilli(createdAt).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))
}

object RecordingStore {
    private val mutex = Mutex()
    private data class Snapshot(val directory: String, val revision: Long, val records: List<SavedRecording>)
    @Volatile private var snapshot: Snapshot? = null
    private var trackedRevision = -1L
    private val changedIds = mutableSetOf<String>()

    private fun markChanged(context: Context, id: String) {
        if (snapshot?.directory != directory(context).absolutePath || trackedRevision != changes.value) {
            snapshot = null
            changedIds.clear()
        }
        changedIds.add(id)
        changes.update { it + 1 }
        trackedRevision = changes.value
    }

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
            .put("colorIndex", 6).put("automaticColor", true).put("revision", 0).put("zoneId", java.time.ZoneId.systemDefault().id)
        write(File(directory(context), "$id.json"), record.toString().toByteArray(Charsets.UTF_8))
        markChanged(context, id)
    }

suspend fun list(context: Context): List<SavedRecording> = withContext(Dispatchers.IO) {
    mutex.withLock {
        cachedList(context) ?: run {
            val folder = directory(context)
            val previous = snapshot?.takeIf { it.directory == folder.absolutePath && trackedRevision == changes.value }
            val records = if (previous != null) {
                val updated = previous.records.associateByTo(mutableMapOf()) { it.id }
                changedIds.forEach { id ->
                    val record = read(context, id)
                    if (record == null) updated.remove(id) else updated[id] = record
                }
                updated.values.sortedByDescending { it.id }
            } else checkNotNull(folder.listFiles()) { "无法读取记录" }.filter { it.extension == "wav" }
                .sortedByDescending { it.name }.mapNotNull { read(context, it.nameWithoutExtension) }
            snapshot = Snapshot(folder.absolutePath, changes.value, records)
            trackedRevision = changes.value
            changedIds.clear()
            records
        }
    }
}

suspend fun get(context: Context, id: String): SavedRecording? = withContext(Dispatchers.IO) {
    mutex.withLock { if (validId(id)) read(context, id) else null }
}

suspend fun exportAll(context: Context, output: java.io.OutputStream, onProgress: suspend (Int, Int) -> Unit = { _, _ -> }): Int = withContext(Dispatchers.IO) {
    val folder = directory(context)
    val ids = mutex.withLock {
        checkNotNull(folder.listFiles()) { "无法读取记录" }
            .filter { it.extension == "wav" && validId(it.nameWithoutExtension) }
            .map { it.nameWithoutExtension }.sorted()
    }
    var count = 0
    onProgress(0, ids.size)
    java.util.zip.ZipOutputStream(output).use { zip ->
        for ((index, id) in ids.withIndex()) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val snapshot = mutex.withLock {
                val record = read(context, id) ?: return@withLock null
                val metadata = File(folder, "$id.json")
                val json = if (metadata.exists()) JSONObject(String(AtomicFile(metadata).readFully(), Charsets.UTF_8))
                    else JSONObject().put("schemaVersion", 1).put("id", id)
                        .put("text", record.text).put("createdAt", record.createdAt)
                        .put("category", record.category).put("archived", record.archived)
                json.put("audio", "$id.wav").put("durationMillis", record.durationMillis)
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


private fun read(context: Context, id: String): SavedRecording? {
    val audio = File(directory(context), "$id.wav")
    if (!audio.isFile) return null
    val metadata = File(directory(context), "$id.json")
    val record = if (metadata.exists()) runCatching { JSONObject(String(AtomicFile(metadata).readFully(), Charsets.UTF_8)) }.getOrNull() else null
    val legacy = File(directory(context), "$id.txt")
    val text = record?.optString("text") ?: if (legacy.exists()) legacy.readText() else ""
    if (text.isBlank()) return null
    val ledger = LedgerEntry.read(record)
    val measurement = MeasurementEntry.read(record)
    val category = when (val saved = record?.optString("category", "note") ?: "note") {
        "ledger" -> if (ledger == null) "note" else saved
        "measurement" -> if (measurement == null) "note" else saved
        else -> saved
    }
    return SavedRecording(id, audio, text, id.substringBefore('-').toLongOrNull() ?: audio.lastModified(),
        ((audio.length() - 44).coerceAtLeast(0) / 32).toInt(),
        category, record?.optString("aiState", "ready") ?: "ready",
        record?.optString("reminderText", "") ?: "", record?.optLong("reminderAt", 0)?.takeIf { it > 0 },
        record?.optString("reminderState", "none") ?: "none", record?.optInt("revision", 0) ?: 0,
        record?.optString("zoneId", java.time.ZoneId.systemDefault().id) ?: java.time.ZoneId.systemDefault().id,
        record?.optString("aiError", "") ?: "", readItems(record), record?.optBoolean("archived", false) ?: false, resolvedRecordColor(record?.optInt("colorIndex", 0) ?: 0, category), ledger, measurement)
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
    require(colorIndex in 1..com.locusable.cuip.recordColorNames.size)
    mutex.withLock {
        if (!validId(id)) return@withLock false
        val current = read(context, id) ?: return@withLock false
        val file = File(directory(context), "$id.json")
        val json = if (file.exists()) JSONObject(String(AtomicFile(file).readFully(), Charsets.UTF_8)) else
            JSONObject().put("id", id).put("text", current.text).put("createdAt", current.createdAt)
        json.put("colorIndex", colorIndex).put("automaticColor", false)
        write(file, json.toString().toByteArray(Charsets.UTF_8))
        markChanged(context, id)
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
        if (json.optBoolean("automaticColor", false)) {
            json.put("colorIndex", resolvedRecordColor(0, json.optString("category", "note")))
        }
        json.put("revision", current.revision + 1).put("schemaVersion", 1)
        write(file, json.toString().toByteArray(Charsets.UTF_8))
        markChanged(context, id)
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
            .put("reminderState", "delivered").put("revision", record.revision + 1)
        write(file, json.toString().toByteArray(Charsets.UTF_8))
        markChanged(context, id)
    }
}

suspend fun archive(context: Context, id: String) {
    update(context, id) { json ->
        json.put("archived", true)
        json.optJSONArray("items")?.let { items ->
            for (index in 0 until items.length()) items.getJSONObject(index).put("archived", true)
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
        } finally { markChanged(context, id) }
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
