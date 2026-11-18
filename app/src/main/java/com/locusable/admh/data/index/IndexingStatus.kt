package com.locusable.admh.data.index

import android.content.Context
import com.locusable.admh.data.IndexProgress
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class IndexingProgress(val phase: String = "idle", val completed: Int = 0, val total: Int = 0) {
    val fraction: Float get() = if (total == 0) 0f else (completed.toFloat() / total).coerceIn(0f, 1f)
}

internal object IndexingStatus {
    private val mutableState = MutableStateFlow(IndexingProgress())
    val state = mutableState.asStateFlow()
    @Volatile var modelAvailable = false


    private fun visible(context: Context) = context.filesDir == context.applicationContext.filesDir

    fun preparing(context: Context, completed: Int, total: Int) {
        if (visible(context)) mutableState.value = IndexingProgress("preparing", completed, total)
    }

    fun progress(index: IndexProgress, available: Boolean): IndexingProgress {
        if (index.complete) return IndexingProgress()
        return IndexingProgress(if (available) "running" else "waiting_model", index.ready, index.total)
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
