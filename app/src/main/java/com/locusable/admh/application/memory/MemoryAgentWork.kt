package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.ListenableWorker.Result
import com.locusable.admh.ai.AiHttpException
import com.locusable.admh.data.memory.JournalWork
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.data.AppStorage
import kotlinx.coroutines.CancellationException

internal class SpeakerBatchPending : Exception()

internal suspend fun recordServiceFailure(context: Context, error: Exception): Boolean {
    val http = error as? AiHttpException
    val status = http?.status ?: 0
    val configuration = status in setOf(401,403,404)
    if (!configuration && status != 429 && status !in 500..599 && error !is java.io.IOException) return false
    val minimum = if (configuration) 6 * 60 * 60_000L else http?.retryAfterMillis ?: 0L
    SessionStore.locked(context) { db ->
        JournalWork.fail(db,JournalWork.PROVIDER,System.currentTimeMillis(),minimumDelay=minimum)
    }
    return true
}

internal suspend fun runMemoryAgentWork(
    context: Context,
    tag: String,
    enqueueContinuation: () -> Unit,
    process: suspend (AiConfig, checkConfig: suspend () -> Unit) -> Boolean,
): Result {
    if (!AppStorage.available()) return Result.retry()
    val job = "worker/$tag"
    return try {
        if (!AiSettings.ready(context)) return Result.success()
        if (!SessionStore.read(context) { JournalWork.ready(it,job) && JournalWork.ready(it,JournalWork.PROVIDER) })
            return Result.success()
        val revision = AiSettings.changes.value
        val config = AiSettings.load(context)
        suspend fun checkConfig() {
            check(revision == AiSettings.changes.value && AiSettings.ready(context))
        }
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (connectivity.activeNetwork == null) return Result.retry()
        val finished = kotlinx.coroutines.withContext(com.locusable.admh.ai.BackgroundNetwork(connectivity)) {
            process(config, ::checkConfig)
        }
        SessionStore.locked(context) { JournalWork.success(it,job) }
        if (!finished) enqueueContinuation()
        Result.success()
    } catch (_: SpeakerBatchPending) {
        Result.retry()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(tag, "Agent work failed: ${error.javaClass.simpleName}")
        try {
            if (!recordServiceFailure(context,error)) {
                SessionStore.locked(context) { JournalWork.fail(it,job,System.currentTimeMillis()) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Result.retry()
        }
        // The regular 15 minute worker wakes the queues. A fresh enqueue must respect the same delay.
        Result.success()
    }
}
