package com.locusable.admh.capture

import android.content.Context
import androidx.work.*
import com.locusable.admh.data.memory.MemoryVectors
import com.locusable.admh.data.memory.TopicVectors
import com.locusable.admh.symbols.*
import kotlinx.coroutines.*
import com.locusable.admh.work.WorkQueue

class MemoryVectorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!com.locusable.admh.data.AppStorage.available()) return@withContext Result.retry()
        try {
            if (EmbeddingModelStore.get(applicationContext).state.value != EmbeddingModelState.Ready) return@withContext Result.success()
            for (memory in MemoryVectors.pending(applicationContext)) {
                ensureActive()
                val vector = SymbolMatcher.embedContent(applicationContext, memory.text) ?: return@withContext Result.retry()
                MemoryVectors.save(applicationContext, memory, vector)
            }
            val topics = TopicVectors.pending(applicationContext)
            for (topic in topics) {
                ensureActive()
                val vector = SymbolMatcher.embedContent(applicationContext, topic.text) ?: return@withContext Result.retry()
                TopicVectors.save(applicationContext, topic, vector)
            }
            if (topics.isNotEmpty() || MemoryVectors.pending(applicationContext).isNotEmpty()) enqueue(applicationContext)
            Result.success()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { Result.retry() }
        catch (_: LinkageError) { Result.retry() }
    }
    companion object {
        fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
            WorkQueue.enqueue<MemoryVectorWorker>(context, "memory-vectors", policy)
        }
    }
}
