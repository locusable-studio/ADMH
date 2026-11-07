package com.locusable.cuip

import android.app.Application
import com.locusable.cuip.reminders.ReminderManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.locusable.cuip.speech.*
import com.locusable.cuip.symbols.*

class CuipApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @OptIn(FlowPreview::class)
    override fun onCreate() {
        super.onCreate()
        if (getProcessName() != packageName) return
        scope.launch {
            combine(RecordingStore.changes, EmbeddingModelStore.get(this@CuipApplication).state) { _, model -> model }
                .debounce(1500)
                .collect { model ->
                    if (model == EmbeddingModelState.Ready) ContentVectorWorker.enqueue(this@CuipApplication)
                }
        }
        ReminderManager.createChannel(this)

        androidx.work.WorkManager.getInstance(this).cancelUniqueWork("refresh-item-symbols")
        scope.launch {
            ReminderManager.recover(this@CuipApplication)
        }
    }
}
