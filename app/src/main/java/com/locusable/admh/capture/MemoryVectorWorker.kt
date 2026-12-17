package com.locusable.admh.capture

import android.content.Context
import androidx.work.*
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.memory.JournalVectors
import com.locusable.admh.symbols.*
import kotlinx.coroutines.*
import com.locusable.admh.work.WorkQueue

class MemoryVectorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!com.locusable.admh.data.AppStorage.available()) return@withContext Result.retry()
        try {
            if (!MemoryVectors.enabled(applicationContext) || EmbeddingModelStore.get(applicationContext).state.value != EmbeddingModelState.Ready) return@withContext Result.success()
            for (memory in MemoryVectors.pending(applicationContext)) {
                ensureActive()
                if (!MemoryVectors.enabled(applicationContext)) return@withContext Result.success()
                val vector = SymbolMatcher.embedContent(applicationContext, memory.text) ?: return@withContext Result.retry()
                MemoryVectors.save(applicationContext, memory, vector)
            }
            for (doc in JournalVectors.pending(applicationContext)) {
                ensureActive()
                if (!MemoryVectors.enabled(applicationContext)) return@withContext Result.success()
                val vector = SymbolMatcher.embedContent(applicationContext, doc.text) ?: return@withContext Result.retry()
                JournalVectors.save(applicationContext, doc, vector)
            }
            if (MemoryVectors.pending(applicationContext).isNotEmpty() || JournalVectors.pending(applicationContext).isNotEmpty())
                enqueue(applicationContext)
            Result.success()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { Result.retry() }
        catch (_: LinkageError) { Result.retry() }
    }
    companion object {
        internal const val WORK_NAME = "memory-vectors"

        fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
            WorkQueue.enqueue<MemoryVectorWorker>(context, WORK_NAME, policy)
        }
    }
}
