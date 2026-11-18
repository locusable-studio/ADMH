package com.locusable.admh.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

internal object WorkQueue {
    inline fun <reified W : ListenableWorker> enqueue(
        context: Context,
        name: String,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP,
        data: Data = Data.EMPTY,
        network: Boolean = false,
        delaySeconds: Long = 0,
    ) {
        val request = OneTimeWorkRequestBuilder<W>()
            .setInputData(data)
            .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        if (network) {
            request.setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        }
        WorkManager.getInstance(context).enqueueUniqueWork(name, policy, request.build())
    }
}
