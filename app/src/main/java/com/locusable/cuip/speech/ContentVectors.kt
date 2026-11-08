package com.locusable.cuip.speech

import android.content.Context
import androidx.work.*
import com.locusable.cuip.symbols.*
import kotlinx.coroutines.*
import java.io.*
import java.security.MessageDigest

internal object ContentVectors {
    const val DIMENSIONS = 384
    private const val VERSION = "content-v1:${EmbeddingModelStore.VERSION}"

    fun source(record: SavedRecording): String = buildString {
        append(record.text.trim())
        if (record.reminderText.isNotBlank()) append("\n").append(record.reminderText.trim())
        record.reminderAt?.let { append("\n").append(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.of(record.zoneId))) }
        record.measurementEntry?.let { append("\n").append(it.metric).append("：").append(it.quantity) }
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

    fun read(record: SavedRecording): FloatArray? = runCatching {
        val file = File(record.audio.parentFile, "${record.id}.vector")
        val bytes = android.util.AtomicFile(file).readFully()
        if (bytes.size != 66 + DIMENSIONS * 4) return null
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readUTF() != fingerprint(record)) return null
            FloatArray(DIMENSIONS) { input.readFloat() }.takeIf { values ->
                values.all { it.isFinite() } && values.any { it != 0f }
            }
        }
    }.getOrNull()
}

class ContentVectorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = EmbeddingModelStore.get(applicationContext)
        if (store.state.value != EmbeddingModelState.Ready) return@withContext Result.success()
        var failed = false
        for (record in RecordingStore.list(applicationContext)) {
            ensureActive()
            if (store.state.value != EmbeddingModelState.Ready) break
            if (record.aiState == "pending" || ContentVectors.read(record) != null) continue
            try {
                val vector = SymbolMatcher.embedContent(applicationContext, ContentVectors.source(record)) ?: break
                ensureActive()
                RecordingStore.saveVector(applicationContext, record, vector)
            } catch (error: CancellationException) { throw error }
            catch (_: Exception) { failed = true }
            catch (_: LinkageError) { return@withContext Result.failure() }
            yield()
        }
        if (failed && runAttemptCount < 2) Result.retry() else Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork("content-vectors",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<ContentVectorWorker>().build())
        }
    }
}
