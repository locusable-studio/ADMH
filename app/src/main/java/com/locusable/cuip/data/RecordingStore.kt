package com.locusable.cuip.data

import android.content.Context
import com.locusable.cuip.appText
import com.locusable.cuip.R
import android.util.AtomicFile
import com.locusable.cuip.speech.ContentVectors
import com.locusable.cuip.speech.DataMigration
import com.locusable.cuip.speech.ItemLocation
import com.locusable.cuip.speech.LedgerEntry
import com.locusable.cuip.speech.MeasurementEntry
import com.locusable.cuip.speech.RECORD_COLOR_COUNT
import com.locusable.cuip.speech.SavedRecording
import com.locusable.cuip.speech.hasTranscriptContent
import com.locusable.cuip.speech.resolvedRecordColor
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

object RecordingStore {
    internal data class OperationNotice(val directory: String, val message: String, val at: Long = System.currentTimeMillis())
    internal val operationNotice = kotlinx.coroutines.flow.MutableStateFlow<OperationNotice?>(null)
    private fun notifyOperation(context: Context, source: JSONObject, message: String) {
        if (source.optLong("createdAt") <= closedConversationAt(context)) return
        operationNotice.value = OperationNotice(context.filesDir.absolutePath, message)
    }

    internal val confirmationSessions = kotlinx.coroutines.flow.MutableStateFlow(UUID.randomUUID().toString())
    private val confirmationSession: String get() = confirmationSessions.value

    internal fun endConfirmationSession() {
        confirmationSessions.value = UUID.randomUUID().toString()
    }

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
        changedIds.add(sourceId(id))
        changes.update { it + 1 }
        trackedRevision = changes.value
    }

    fun cachedList(context: Context): List<SavedRecording>? = snapshot?.takeIf {
        it.directory == File(context.filesDir, "recordings").absolutePath && it.revision == changes.value
    }?.records
    val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private fun directory(context: Context) = File(context.filesDir, "recordings").apply { mkdirs() }

    private fun database(context: Context): RecordingDatabase = RecordingDatabase.get(context).also { db ->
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

    private fun persist(context: Context, id: String, metadata: JSONObject) {
        database(context).save(id, metadata)
    }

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

    internal fun closeConversation(context: Context) {
        context.getSharedPreferences("conversation_visibility", Context.MODE_PRIVATE).edit()
            .putLong(context.filesDir.absolutePath, System.currentTimeMillis()).apply()
        operationNotice.value = null
        changes.update { it + 1 }
    }

    private fun closedConversationAt(context: Context): Long =
        context.getSharedPreferences("conversation_visibility", Context.MODE_PRIVATE)
            .getLong(context.filesDir.absolutePath, 0L)

    internal fun visibleConversation(context: Context, records: List<SavedRecording>): SavedRecording? {
        val closedAt = closedConversationAt(context)
        return records.firstOrNull { !it.archived && !it.intakeComplete && it.createdAt > closedAt }
    }

    internal suspend fun conversation(context: Context): SavedRecording? = visibleConversation(context, list(context))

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
                .put("text", turns.joinUserText()).put("aiState", "pending").put("aiError", "")
                .put("category", "pending").put("revision", current.revision + 1)
                .put("reminderAt", 0).put("reminderState", "none")
            val pending = root.optJSONObject("operationConfirmation")
            if (pending == null) root.put("confirmationSession", confirmationSession)
            if (pending != null) {
                val answer = text.lowercase(java.util.Locale.ROOT).trim().trimEnd('。', '！', '!', '.', '，', ',').trim()
                when (answer) {
                    "确认", "确认执行", "确认归档", "确认完成", "确定", "confirm", "yes" -> {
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

    private fun org.json.JSONArray.joinUserText() = (0 until length()).joinToString("\n") { getJSONObject(it).getString("text") }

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

    internal suspend fun conversationContext(context: Context, id: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock { metadata(context, id)?.optJSONArray("conversationTurns")?.toString() }
    }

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
            .put("schemaVersion", 1).put("confirmationSession", confirmationSession).put("vectorEligible", true).put("category", "pending").put("aiState", if (aiReady) "pending" else "awaiting_model")
            .put("colorIndex", 6).put("automaticColor", true).put("revision", 0).put("zoneId", java.time.ZoneId.systemDefault().id)
        persist(context, id, record)
        markChanged(context, id)
    }

    suspend fun list(context: Context): List<SavedRecording> = withContext(Dispatchers.IO) {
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
                val ordered = records.sortedWith(compareByDescending<SavedRecording> { it.sourceId }
                    .thenBy { it.id.substringAfterLast("-c", "0").toIntOrNull() ?: 0 })
                snapshot = Snapshot(path, changes.value, ordered)
                trackedRevision = changes.value
                changedIds.clear()
                ordered
            }
        }
    }

    suspend fun get(context: Context, id: String): SavedRecording? = withContext(Dispatchers.IO) {
        mutex.withLock { if (validId(id)) read(context, id) else null }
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


    private fun sourceId(id: String): String = Regex("^([0-9]+-[a-fA-F0-9-]{36})-c[0-9]+$").matchEntire(id)?.groupValues?.get(1) ?: id

    private fun metadata(context: Context, id: String): JSONObject? = database(context).read(sourceId(id))

    private fun entry(root: JSONObject?, id: String): JSONObject? {
        if (sourceId(id) == id) return root
        val cards = root?.optJSONArray("cards") ?: return null
        return (0 until cards.length()).map { cards.getJSONObject(it) }.firstOrNull { it.optString("id") == id && !it.optBoolean("deleted") }
    }

    private fun readCards(context: Context, id: String): List<SavedRecording> {
        val root = metadata(context, id)
        val cards = root?.optJSONArray("cards") ?: return listOfNotNull(read(context, id, root))
        return (0 until cards.length()).mapNotNull { read(context, cards.getJSONObject(it).getString("id"), root) }
    }

    private fun read(context: Context, id: String, metadata: JSONObject? = metadata(context, id)): SavedRecording? {
        val source = sourceId(id)
        val root = metadata ?: return null
        val turn = root.optString("conversationAudio")?.takeIf { validId(it) }
        val audio = if (turn == null) File(directory(context), "$source.wav")
            else File(directory(context), ".conversation-audio/$source/$turn.wav")
        if (!audio.isFile) return null
        val record = entry(root, id)
        if (source != id && record == null) return null
        val text = record?.optString("text").orEmpty()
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
            record?.optString("aiError", "") ?: "", readItems(record), record?.optBoolean("archived", false) ?: false, resolvedRecordColor(record?.optInt("colorIndex", 0) ?: 0, category), ledger, measurement, source, root.optString("text", text), record?.optBoolean("vectorEligible", false) ?: false)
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

    internal suspend fun commitIntake(context: Context, expected: SavedRecording, drafts: List<JSONObject>): Boolean = withContext(Dispatchers.IO) {
        require(drafts.isNotEmpty())
        require(drafts.joinToString("") { it.getString("text") }.trimEnd() == expected.text.trimEnd())
        val needsConfirmation = drafts.any { it.optString("aiState") in setOf("needs_confirmation", "error") }
        if (needsConfirmation) require(drafts.size == 1 && drafts.single().getString("category") == "note" &&
            drafts.single().optLong("reminderAt") == 0L && drafts.single().optString("reminderState") == "none")
        mutex.withLock {
            val current = read(context, expected.id) ?: return@withLock false
            if (current.archived || current.revision != expected.revision || current.aiState != "pending") return@withLock false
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
                    record.id to com.locusable.cuip.ai.CardMemory(record.id, record.revision, record.text, record.category, record.createdAt,
                        record.items.map { it.name }, record.ledgerEntry?.people.orEmpty(), record.ledgerEntry?.items.orEmpty())
                }
                com.locusable.cuip.ai.IntakeReview.validate(expected.text, drafts, memories, if (manual) drafts.size else 12)
            }
            val root = metadata(context, expected.id) ?: return@withLock false
            val operations = drafts.filter { it.optString("operation", "create") != "create" }
            val futureReminders = operations.filter { it.optString("operation") in setOf("complete", "archive") }
                .mapNotNull { read(context, it.getJSONObject("memoryReference").getString("id")) }
                .filter { it.reminderState == "scheduled" && (it.reminderAt ?: 0) > System.currentTimeMillis() }
            val fingerprint = com.locusable.cuip.ai.IntakeReview.fingerprint(drafts)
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
                    val changes = patch.keys().asSequence().filter { it != "reminderState" }.map { field ->
                        fun time(value: Long) = java.time.Instant.ofEpochMilli(value).atZone(java.time.ZoneId.of(target.zoneId))
                            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                        val before = when (field) { "text" -> target.text; "reminderText" -> target.reminderTitle; else -> target.reminderAt?.let(::time).orEmpty() }
                        val after = if (field == "reminderAt") time(patch.getLong(field)) else patch.getString(field)
                        "$before → $after"
                    }.joinToString("\n")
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
                        patch.keys().forEach { key -> target.put(key, patch.get(key)) }
                        if (patch.has("reminderAt")) target.put("reminderState", "scheduled")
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
            changedRoots[expected.id] = root
            database(context).saveAll(changedRoots)
            changedTargets.forEach { id ->
                markChanged(context, id)
                read(context, id)?.let { ReminderManager.schedule(context, it) }
            }
            if (!manual && operations.isNotEmpty()) notifyOperation(context, root, operations.map { appText(when (it.getString("operation")) {
                "archive" -> R.string.operation_archived
                "complete" -> R.string.operation_completed
                else -> R.string.operation_updated
            }) }.distinct().joinToString(" · "))
            markChanged(context, expected.id)
            readCards(context, expected.id).forEach { ReminderManager.schedule(context, it) }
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
            val root = metadata(context, id) ?: return@withLock
            val json = entry(root, id) ?: return@withLock
            json.put("reminderState", "delivered").put("revision", record.revision + 1)
            if (json !== root) root.put("revision", root.optInt("revision") + 1)
            persist(context, sourceId(id), root)
            markChanged(context, id)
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

    internal suspend fun requestArchive(context: Context, records: List<SavedRecording>, session: String = confirmationSession) = withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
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

    internal suspend fun saveVector(context: Context, expected: SavedRecording, vector: FloatArray): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!validId(expected.id)) return@withLock false
            val current = read(context, expected.id) ?: return@withLock false
            if (ContentVectors.fingerprint(current) != ContentVectors.fingerprint(expected)) return@withLock false
            database(context).dirtyVector(sourceId(expected.id))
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
