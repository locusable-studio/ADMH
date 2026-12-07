package com.locusable.admh.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

class WidgetDateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED)) return
        WidgetList.entries.forEach { refreshMemoryWidgets(context, it) }
        WidgetDayRefreshWorker.schedule(context)
    }

    companion object {
        internal fun register(context: Context) {
            ContextCompat.registerReceiver(context, WidgetDateReceiver(), IntentFilter(Intent.ACTION_DATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED)
        }
    }
}
