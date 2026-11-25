package com.locusable.admh.application.memory

import android.content.Context
import android.util.Log
import androidx.work.ListenableWorker.Result
import com.locusable.admh.agent.AgentPausedException
import com.locusable.admh.agent.AgentRequestLimitException
import com.locusable.admh.ai.RequestContextLimitException
import com.locusable.admh.agent.AgentTurnLimitException
import com.locusable.admh.ai.AiConfig
import com.locusable.admh.ai.AiSettings
import com.locusable.admh.data.AppStorage
import kotlinx.coroutines.CancellationException

internal suspend fun runMemoryAgentWork(
    context: Context,
    tag: String,
    enqueueContinuation: () -> Unit,
    beforeModelCheck: suspend () -> Unit = {},
    process: suspend (AiConfig, checkConfig: suspend () -> Unit) -> Boolean,
): Result {
    if (!AppStorage.available()) return Result.retry()
    return try {
        beforeModelCheck()
        if (!AiSettings.ready(context)) return Result.success()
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
        if (!finished) enqueueContinuation()
        Result.success()
    } catch (error: CancellationException) {
        throw error
    } catch (error: com.locusable.admh.ai.AiTransportException) {
        Log.w(tag, "Waiting for AI service: " + error.cause?.javaClass?.simpleName)
        com.locusable.admh.ai.ResponsesClient.awaitRecovery(error)
        enqueueContinuation()
        Result.success()
    } catch (error: AgentRequestLimitException) {
        Log.w(tag, error.message.orEmpty())
        Result.failure()
    } catch (error: RequestContextLimitException) {
        Log.w(tag, error.message.orEmpty())
        Result.failure()
    } catch (_: AgentTurnLimitException) {
        Log.w(tag, "Agent reached turn limit")
        Result.failure()
    } catch (_: AgentPausedException) {
        enqueueContinuation()
        Result.success()
    } catch (error: Exception) {
        Log.w(tag, "Agent work failed: ${error.javaClass.simpleName}")
        Result.retry()
    }
}
