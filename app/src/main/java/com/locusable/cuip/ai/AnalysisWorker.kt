package com.locusable.cuip.ai

import android.content.Context
import androidx.work.*
import com.locusable.cuip.speech.RecordingStore
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

class AnalysisWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        if (inputData.getString("origin") != "new-record-v2") return Result.success()
        val id = inputData.getString("id") ?: return Result.failure()
        val record = RecordingStore.get(applicationContext, id) ?: return Result.success()
        if (record.archived || record.aiState != "pending") return Result.success()
        if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
        return try {
            val config = AiSettings.load(applicationContext, AiProfile.JEV)
            val decision = ContentAnalysis.parseDecision(ResponsesClient.request(config, AiProfile.JEV,
                ContentAnalysis.classificationRequest(config, record.text)))
            val category = decision.category
            val extraction = if (category == "todo") {
                if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
                val defaults = com.locusable.cuip.AssistantPreferences.load(applicationContext).reminder
                val general = AiSettings.load(applicationContext)
                ContentAnalysis.parseExtraction(ContentAnalysis.outputText(ResponsesClient.request(general, AiProfile.GENERAL,
                    ContentAnalysis.extractionRequest(general, record.text, record.createdAt, record.zoneId, defaults))), record.text, record.createdAt, record.zoneId, defaults)
            } else null
            val items = if (category == "item") {
                if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
                val general = AiSettings.load(applicationContext)
                ContentAnalysis.parseItems(ContentAnalysis.outputText(ResponsesClient.request(general, AiProfile.GENERAL,
                    ContentAnalysis.itemRequest(general, record.text))), record.text)
            } else emptyList()
            if (category == "item" && items.none { it.location.isNotBlank() }) return saveAsNote(id, record.revision, decision)
            val measurement = if (category == "measurement") {
                if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
                val general = AiSettings.load(applicationContext)
                ContentAnalysis.parseMeasurement(ContentAnalysis.outputText(ResponsesClient.request(general, AiProfile.GENERAL,
                    ContentAnalysis.measurementRequest(general, record.text))), record.text)
                    ?: return saveAsNote(id, record.revision, decision)
            } else null
            val ledger = if (category == "ledger") {
                if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
                val general = AiSettings.load(applicationContext)
                ContentAnalysis.parseLedger(ContentAnalysis.outputText(ResponsesClient.request(general, AiProfile.GENERAL,
                    ContentAnalysis.ledgerRequest(general, record.text))), record.text)
            } else null
            if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
            val symbols = com.locusable.cuip.symbols.SymbolMatcher.match(applicationContext, items.map { it.name })
            val resolvedItems = items.mapIndexed { index, item -> item.copy(symbol = symbols[index]) }
            if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
            RecordingStore.update(applicationContext, id, record.revision) {
                it.put("decision", decision.toJson()).put("category", category).put("aiState", "ready").put("aiError", "")
                    .put("ledgerEntry", ledger?.toJson() ?: org.json.JSONObject.NULL)
                    .put("measurementEntry", measurement?.toJson() ?: org.json.JSONObject.NULL)
                    .put("reminderText", extraction?.content ?: "")
                    .put("reminderAt", extraction?.dueAt ?: 0)
                    .put("items", org.json.JSONArray().apply { resolvedItems.forEach { item ->
                        put(org.json.JSONObject().put("name", item.name).put("location", item.location).put("symbol", item.symbol))
                    } })
                    .put("reminderState", if (category != "todo") "none" else if (extraction?.dueAt != null) "scheduled" else "needs_time")
            }
            Result.success()
        } catch (error: CancellationException) { throw error }
        catch (error: Exception) {
            if (!AiSettings.ready(applicationContext)) return saveAsNote(id, record.revision)
            val retry = (error is java.io.IOException || (error is AiHttpException && (error.status == 429 || error.status >= 500))) && runAttemptCount < 3
            if (!retry) RecordingStore.update(applicationContext, id, record.revision) {
                it.put("category", "note").put("items", org.json.JSONArray())
                    .put("ledgerEntry", org.json.JSONObject.NULL)
                    .put("measurementEntry", org.json.JSONObject.NULL)
                    .put("reminderAt", 0).put("reminderText", "").put("reminderState", "none")
                    .put("aiState", "error").put("aiError", ResponsesClient.userMessage(error))
            }
            if (retry) Result.retry() else Result.failure()
        }
    }

private suspend fun saveAsNote(id: String, revision: Int, decision: CategoryDecision? = null): Result {
    RecordingStore.update(applicationContext, id, revision) {
        if (decision != null) it.put("decision", decision.toJson())
        it.put("category", "note").put("aiState", "ready").put("aiError", "")
            .put("ledgerEntry", org.json.JSONObject.NULL)
            .put("measurementEntry", org.json.JSONObject.NULL)
            .put("items", org.json.JSONArray()).put("reminderAt", 0)
            .put("reminderText", "").put("reminderState", "none")
    }
    return Result.success()
}

    companion object {
        fun enqueue(context: Context, id: String, replace: Boolean = false) {
            val request = OneTimeWorkRequestBuilder<AnalysisWorker>()
                .setInputData(workDataOf("id" to id, "origin" to "new-record-v2"))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build()
            WorkManager.getInstance(context).enqueueUniqueWork("analyze-$id", if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP, request)
        }
    }
}
