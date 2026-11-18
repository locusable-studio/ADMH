package com.locusable.admh.capture

import android.content.Context
import androidx.work.*

class HourlySummaryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}
