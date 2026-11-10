package com.locusable.cuip.data.migration

import android.content.Context
import com.locusable.cuip.data.IndexProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class MigrationProgress(val phase: String = "idle", val completed: Int = 0, val total: Int = 0) {
    val fraction: Float get() = if (total == 0) 0f else (completed.toFloat() / total).coerceIn(0f, 1f)
}

internal object DataMigration {
    private val mutableState = MutableStateFlow(MigrationProgress())
    val state = mutableState.asStateFlow()
    @Volatile var modelAvailable = false

    fun version(context: Context): Long = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode

    private fun visible(context: Context) = context.filesDir == context.applicationContext.filesDir

    fun preparing(context: Context, completed: Int, total: Int) {
        if (visible(context)) mutableState.value = MigrationProgress("preparing", completed, total)
    }

    fun progress(index: IndexProgress, available: Boolean): MigrationProgress {
        if (index.complete) return MigrationProgress()
        return MigrationProgress(if (available) "running" else "waiting_model", index.ready, index.total)
    }

    fun publish(context: Context, index: IndexProgress) {
        if (visible(context)) mutableState.value = progress(index, modelAvailable)
    }

    fun advanced() {
        val current = mutableState.value
        if (current.phase == "running") mutableState.value = current.copy(completed = (current.completed + 1).coerceAtMost(current.total))
    }

    fun failed() { mutableState.value = mutableState.value.copy(phase = "failed") }
}
