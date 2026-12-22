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

internal fun serviceDelay(error: Exception): Long? =
    (error as? AiHttpException)?.takeIf { it.status == 429 || it.status == 503 }
        ?.retryAfterMillis?.takeIf { it > 0 }

internal suspend fun runMemoryAgentWork(
    context: Context,
    tag: String,
    enqueueContinuation: () -> Unit,
    process: suspend (AiConfig, checkConfig: suspend () -> Unit) -> Boolean,
): Result {
    fun retry(): Result {
        JournalRetryWorker.schedule(context,JournalWork.RETRY_MILLIS)
        return Result.success()
    }
    if (!AppStorage.available()) return retry()
    var service: String? = null
    return try {
        if (!AiSettings.ready(context)) return Result.success()
        val revision = AiSettings.changes.value
        val config = AiSettings.load(context)
        val provider = (config.endpoint() + "\n" + config.model.trim()).toByteArray()
        val key = java.security.MessageDigest.getInstance("SHA-256").digest(provider).joinToString("") { "%02x".format(it) }
        service = "provider/$tag/$key"
        if (!SessionStore.read(context) { JournalWork.ready(it,service) }) {
            JournalRetryWorker.schedulePending(context)
            return Result.success()
        }
        suspend fun checkConfig() {
            check(revision == AiSettings.changes.value && AiSettings.ready(context))
        }
        val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (connectivity.activeNetwork == null) return retry()
        val finished = kotlinx.coroutines.withContext(com.locusable.admh.ai.BackgroundNetwork(connectivity)) {
            process(config, ::checkConfig)
        }
        JournalRetryWorker.schedulePending(context)
        if (!finished) enqueueContinuation()
        Result.success()
    } catch (_: SpeakerBatchPending) {
        retry()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(tag, "Agent work failed: ${error.javaClass.simpleName}")
        val delay = serviceDelay(error)
        if (delay != null && service != null) {
            SessionStore.locked(context) { JournalWork.defer(it,service,System.currentTimeMillis(),delay) }
            JournalRetryWorker.schedulePending(context)
            Result.success()
        } else if (error is AiHttpException && error.status in setOf(401,403,404)) {
            Result.success()
        } else {
            retry()
        }
    }
}
