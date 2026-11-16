package com.locusable.admh.data

import android.content.Context
import android.util.AtomicFile
import com.locusable.admh.data.migration.DataMigration
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.domain.card.ItemLocation
import com.locusable.admh.domain.card.LedgerEntry
import com.locusable.admh.domain.card.MeasurementEntry
import com.locusable.admh.domain.card.resolvedRecordColor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal object RecordStorage {
    internal val mutex = Mutex()
    private data class Snapshot(val directory: String, val revision: Long, val records: List<CardRecord>)
    @Volatile private var snapshot: Snapshot? = null
    private var trackedRevision = -1L
    private val changedIds = mutableSetOf<String>()

    internal fun markChanged(context: Context, id: String) {
        if (snapshot?.directory != directory(context).absolutePath || trackedRevision != changes.value) {
            snapshot = null
            changedIds.clear()
        }
        changedIds.add(sourceId(id))
        changeVersion.update { it + 1 }
        trackedRevision = changes.value
    }

    fun cachedList(context: Context): List<CardRecord>? = snapshot?.takeIf {
        it.directory == File(context.filesDir, "recordings").absolutePath && it.revision == changes.value
    }?.records
    private val changeVersion = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val changes = changeVersion.asStateFlow()
    internal fun invalidate() { changeVersion.update { it + 1 } }
    internal fun directory(context: Context) = File(context.filesDir, "recordings").apply { mkdirs() }

    internal fun database(context: Context): RecordingDatabase = RecordingDatabase.get(context).also { db ->
        val folder = directory(context)
        db.importLegacy(
            ids = { checkNotNull(folder.listFiles()).filter { it.extension == "wav" && validId(it.nameWithoutExtension) }
                .map { it.nameWithoutExtension } },
            read = { id ->
                val metadata = AtomicFile(File(folder, "$id.json"))
                val legacyText = File(folder, "$id.txt")
                if (metadata.baseFile.exists() || File(folder, "$id.json.bak").exists()) {
                    JSONObject(String(metadata.readFully(), Charsets.UTF_8))
                } else if (legacyText.isFile && legacyText.readText().isNotBlank()) {
                    JSONObject().put("id", id).put("text", legacyText.readText()).put("category", "note")
                } else null
            },
            progress = { completed, total -> DataMigration.preparing(context, completed, total) },
        )
    }

    internal fun persist(context: Context, id: String, metadata: JSONObject) {
        database(context).save(id, metadata)
    }

    suspend fun list(context: Context): List<CardRecord> = withContext(Dispatchers.IO) {
        mutex.withLock {
            cachedList(context) ?: run {
                val path = directory(context).absolutePath
                val previous = snapshot?.takeIf { it.directory == path && trackedRevision == changes.value }
                val records = if (previous != null) {
                    val updated = previous.records.associateByTo(mutableMapOf()) { it.id }
                    changedIds.forEach { id ->
                        updated.entries.removeAll { it.value.sourceId == id }
                        readCards(context, id).forEach { updated[it.id] = it }
                    }
                    updated.values.toList()
                } else database(context).sourceIds().flatMap { readCards(context, it) }
                val ordered = records.sortedWith(compareByDescending<CardRecord> { it.sourceId }
                    .thenBy { it.id.substringAfterLast("-c", "0").toIntOrNull() ?: 0 })
                snapshot = Snapshot(path, changes.value, ordered)
                trackedRevision = changes.value
                changedIds.clear()
                ordered
            }
        }
    }

    suspend fun get(context: Context, id: String): CardRecord? = withContext(Dispatchers.IO) {
        mutex.withLock { if (validId(id)) read(context, id) else null }
    }

    internal fun sourceId(id: String): String = Regex("^([0-9]+-[a-fA-F0-9-]{36})-c[0-9]+$").matchEntire(id)?.groupValues?.get(1) ?: id

    internal fun metadata(context: Context, id: String): JSONObject? = database(context).read(sourceId(id))

    internal fun entry(root: JSONObject?, id: String): JSONObject? {
        if (sourceId(id) == id) return root
        val cards = root?.optJSONArray("cards") ?: return null
        return (0 until cards.length()).map { cards.getJSONObject(it) }.firstOrNull { it.optString("id") == id && !it.optBoolean("deleted") }
    }

    internal fun readCards(context: Context, id: String): List<CardRecord> {
        val root = metadata(context, id)
        if (root?.optBoolean("conversationOnly") == true) return emptyList()
        val cards = root?.optJSONArray("cards") ?: return listOfNotNull(read(context, id, root))
        return (0 until cards.length()).mapNotNull { read(context, cards.getJSONObject(it).getString("id"), root) }
    }

    internal fun read(context: Context, id: String, metadata: JSONObject? = metadata(context, id)): CardRecord? {
        val source = sourceId(id)
        val root = metadata ?: return null
        val turn = root.optString("conversationAudio")?.takeIf { validId(it) }
        val audio = if (turn == null) File(directory(context), "$source.wav")
            else File(directory(context), ".conversation-audio/$source/$turn.wav")
        val record = entry(root, id)
        if (source != id && record == null) return null
        val text = if (record?.optString("category") == "note" && record.optString("aiState") == "ready")
            record.optString("noteText").ifBlank { record.optString("text") } else record?.optString("text").orEmpty()
        if (text.isBlank()) return null
        val ledger = LedgerEntry.read(record)
        val measurement = MeasurementEntry.read(record)
        val category = when (val saved = record?.optString("category", "note") ?: "note") {
            "ledger" -> if (ledger == null) "note" else saved
            "measurement" -> if (measurement == null) "note" else saved
            else -> saved
        }
        return CardRecord(id, audio, text, id.substringBefore('-').toLongOrNull() ?: audio.lastModified(),
            root.optInt("durationMillis", ((audio.length() - 44).coerceAtLeast(0) / 32).toInt()),
            category, record?.optString("aiState", "ready") ?: "ready",
            record?.optString("reminderText", "") ?: "", record?.optLong("reminderAt", 0)?.takeIf { it > 0 },
            record?.optString("reminderState", "none") ?: "none", record?.optInt("revision", 0) ?: 0,
            record?.optString("zoneId", java.time.ZoneId.systemDefault().id) ?: java.time.ZoneId.systemDefault().id,
            record?.optString("aiError", "") ?: "", readItems(record), record?.optBoolean("archived", false) ?: false, resolvedRecordColor(if (record?.optBoolean("automaticColor", false) == true) 0 else record?.optInt("colorIndex", 0) ?: 0, category), ledger, measurement, source, root.optString("sourceText", root.optString("text", text)), record?.optBoolean("vectorEligible", false) ?: false,
            root.optString("harnessSessionId"), record?.optString("title").orEmpty(),
            record?.optJSONArray("tags")?.let { values -> (0 until values.length()).map { values.getString(it) } }.orEmpty(),
            record?.optJSONArray("memorySources")?.let { values -> (0 until values.length()).map { values.getString(it) } }.orEmpty(),
            suggestedReminderAt = record?.optLong("suggestedReminderAt", 0)?.takeIf { it > 0 })
    }

    internal fun readItems(record: JSONObject?): List<ItemLocation> {
        val array = record?.optJSONArray("items") ?: return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val name = item.optString("name").trim()
            if (name.isBlank()) null else ItemLocation(name, item.optString("location").trim(), item.optBoolean("archived", false), item.optString("symbol", "inventory_2"))
        }
    }

    internal fun validId(id: String) = id.matches(Regex("[0-9]+-[a-fA-F0-9-]+"))

    internal fun write(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Throwable) {
            atomic.failWrite(stream)
            throw error
        }
    }}
