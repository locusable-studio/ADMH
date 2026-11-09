package com.locusable.cuip.speech

import com.locusable.cuip.data.RecordingStore

import android.content.Context
import androidx.work.*
import com.locusable.cuip.symbols.*
import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest

internal object ContentVectors {
    const val DIMENSIONS = 384
    const val VERSION = "content-v2:${EmbeddingModelStore.VERSION}"

    fun source(record: SavedRecording): String = buildString {
        append(record.text.trim())
        if (record.reminderText.isNotBlank()) append("\n").append(record.reminderText.trim())
        record.reminderAt?.let { append("\n").append(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.of(record.zoneId))) }
        record.measurementEntry?.let { append("\n").append(it.metric).append("：").append(it.quantity) }
        record.ledgerEntry?.let {
            append("\n").append(it.typeLabel).append("：").append(it.amountLabel)
            if (it.people.isNotEmpty()) append("\n").append(it.people.joinToString("、"))
            if (it.items.isNotEmpty()) append("\n").append(it.items.joinToString("、"))
        }
        record.items.forEach { append("\n").append(it.name.trim()).append("：").append(it.location.trim()) }
    }

    fun fingerprint(record: SavedRecording): String = MessageDigest.getInstance("SHA-256")
        .digest((VERSION + "\n" + source(record)).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun serialize(record: SavedRecording, vector: FloatArray): ByteArray {
        require(vector.size == DIMENSIONS && vector.all { it.isFinite() } && vector.any { it != 0f })
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeUTF(fingerprint(record))
                vector.forEach(out::writeFloat)
            }
        }.toByteArray()
    }

    fun read(record: SavedRecording): FloatArray? = read(File(record.audio.parentFile, "${record.id}.vector"), fingerprint(record))

    fun read(file: File, fingerprint: String): FloatArray? = runCatching {
        val bytes = android.util.AtomicFile(file).readFully()
        if (bytes.size != 66 + DIMENSIONS * 4) return null
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readUTF() != fingerprint) return null
            FloatArray(DIMENSIONS) { input.readFloat() }.takeIf { values ->
                values.all { it.isFinite() } && values.any { it != 0f }
            }
        }
    }.getOrNull()
}

class ContentVectorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val store = EmbeddingModelStore.get(applicationContext)
            DataMigration.modelAvailable = store.state.value == EmbeddingModelState.Ready
            val pending = RecordingStore.pendingVectors(applicationContext)
            if (!DataMigration.modelAvailable) return@withContext Result.success()
            var failed = false
            var completed = 0
            for ((index, job) in pending.take(32).withIndex()) {
                ensureActive()
                if (store.state.value != EmbeddingModelState.Ready) {
                    DataMigration.modelAvailable = false
                    break
                }
                val (id, fingerprint) = job
                val record = RecordingStore.get(applicationContext, id) ?: continue
                if (!record.intakeComplete || ContentVectors.fingerprint(record) != fingerprint) continue
                try {
                    val vector = ContentVectors.read(record) ?: SymbolMatcher.embedContent(applicationContext, ContentVectors.source(record))
                    if (vector == null) {
                        failed = failed || store.state.value == EmbeddingModelState.Ready
                        break
                    }
                    ensureActive()
                    if (RecordingStore.saveVector(applicationContext, record, vector)) {
                        completed++
                        DataMigration.advanced()
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { failed = true }
                if ((index + 1) % 8 == 0) RecordingStore.pendingVectors(applicationContext)
                yield()
            }
            DataMigration.modelAvailable = store.state.value == EmbeddingModelState.Ready
            val remaining = RecordingStore.pendingVectors(applicationContext)
            if (DataMigration.modelAvailable && remaining.isNotEmpty() && completed == 0) failed = true
            if (failed) DataMigration.failed()
            if (failed) Result.retry() else {
                if (DataMigration.modelAvailable && remaining.isNotEmpty()) enqueue(applicationContext)
                Result.success()
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { DataMigration.failed(); Result.retry() }
        catch (_: LinkageError) { DataMigration.failed(); Result.failure() }
    }

    companion object {
        fun enqueue(context: Context, replace: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork("content-vectors",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<ContentVectorWorker>().build())
        }
    }
}
