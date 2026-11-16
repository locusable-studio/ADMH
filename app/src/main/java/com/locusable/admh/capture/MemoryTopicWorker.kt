package com.locusable.admh.capture

import android.content.Context
import androidx.work.*
import com.locusable.admh.ai.*

class MemoryTopicWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result = Result.success()
}
