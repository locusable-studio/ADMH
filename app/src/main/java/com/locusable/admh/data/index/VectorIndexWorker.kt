package com.locusable.admh.data.index

import android.content.Context
import androidx.work.*
import com.locusable.admh.data.CardRepository
import com.locusable.admh.symbols.*
import java.io.*
import kotlinx.coroutines.*

class VectorIndexWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!com.locusable.admh.data.AppStorage.available()) return@withContext Result.retry()
        try {
            val store = EmbeddingModelStore.get(applicationContext)
            IndexingStatus.modelAvailable = store.state.value == EmbeddingModelState.Ready
            val pending = CardRepository.pendingVectors(applicationContext)
            if (!IndexingStatus.modelAvailable) return@withContext Result.success()
            var failed = false
            var completed = 0
            for ((index, job) in pending.take(32).withIndex()) {
                ensureActive()
                if (store.state.value != EmbeddingModelState.Ready) {
                    IndexingStatus.modelAvailable = false
                    break
                }
                val (id, fingerprint) = job
                val record = CardRepository.get(applicationContext, id) ?: continue
                if (!record.intakeComplete || ContentVectors.fingerprint(record) != fingerprint) continue
                try {
                    val vector = ContentVectors.read(record) ?: SymbolMatcher.embedContent(applicationContext, ContentVectors.source(record))
                    if (vector == null) {
                        failed = failed || store.state.value == EmbeddingModelState.Ready
                        break
                    }
                    ensureActive()
                    if (CardRepository.saveVector(applicationContext, record, vector)) {
                        completed++
                        IndexingStatus.advanced()
                    }
                } catch (error: CancellationException) { throw error }
                catch (_: Exception) { failed = true }
                if ((index + 1) % 8 == 0) CardRepository.pendingVectors(applicationContext)
                yield()
            }
            IndexingStatus.modelAvailable = store.state.value == EmbeddingModelState.Ready
            val remaining = CardRepository.pendingVectors(applicationContext)
            if (IndexingStatus.modelAvailable && remaining.isNotEmpty() && completed == 0) failed = true
            if (failed) IndexingStatus.failed()
            if (failed) Result.retry() else {
                if (IndexingStatus.modelAvailable && remaining.isNotEmpty()) enqueue(applicationContext)
                Result.success()
            }
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { IndexingStatus.failed(); Result.retry() }
        catch (_: LinkageError) { IndexingStatus.failed(); Result.failure() }
    }

    companion object {
        fun enqueue(context: Context, replace: Boolean = false) {
            WorkManager.getInstance(context).enqueueUniqueWork("content-vectors",
                if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE,
                OneTimeWorkRequestBuilder<VectorIndexWorker>().build())
        }
    }
}
