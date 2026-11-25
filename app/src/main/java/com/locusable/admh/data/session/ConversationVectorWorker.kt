package com.locusable.admh.data.session

import android.content.Context
import androidx.work.*
import com.locusable.admh.symbols.*
import kotlinx.coroutines.*
import com.locusable.admh.work.WorkQueue

class ConversationVectorWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!com.locusable.admh.data.AppStorage.available()) return@withContext Result.retry()
        try {
            if (EmbeddingModelStore.get(applicationContext).state.value != EmbeddingModelState.Ready) return@withContext Result.success()
            for (source in ConversationVectors.pending(applicationContext)) {
                ensureActive()
                val vector = SymbolMatcher.embedContent(applicationContext, source.text) ?: return@withContext Result.retry()
                ConversationVectors.save(applicationContext, source, vector)
                yield()
            }
            if (ConversationVectors.pending(applicationContext).isNotEmpty()) enqueue(applicationContext)
            Result.success()
        } catch (error: CancellationException) { throw error }
        catch (_: Exception) { Result.retry() }
        catch (_: LinkageError) { Result.retry() }
    }
    companion object {
        fun enqueue(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE) {
            WorkQueue.enqueue<ConversationVectorWorker>(context, "conversation-vectors", policy)
        }
    }
}
