package com.locusable.cuip

import android.app.Application
import com.locusable.cuip.reminders.ReminderManager
import kotlinx.coroutines.*

class CuipApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onCreate() {
        super.onCreate()
        ReminderManager.createChannel(this)
        androidx.work.WorkManager.getInstance(this).cancelUniqueWork("refresh-item-symbols")
        scope.launch {
            ReminderManager.recover(this@CuipApplication)
        }
    }
}
