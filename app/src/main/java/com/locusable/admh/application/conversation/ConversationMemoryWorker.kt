package com.locusable.admh.application.conversation

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

// Complete work persisted by older app versions without reading or updating preferences.
class ConversationMemoryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = Result.success()
}
