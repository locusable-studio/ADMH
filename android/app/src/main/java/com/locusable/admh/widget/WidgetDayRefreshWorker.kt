package com.locusable.admh.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.locusable.admh.work.WorkQueue
import java.time.ZonedDateTime

class WidgetDayRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        WidgetList.entries.forEach { refreshMemoryWidgets(applicationContext, it) }
        schedule(applicationContext)
        return Result.success()
    }

    companion object {
        internal fun schedule(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            if (WidgetList.entries.none { manager.getAppWidgetIds(ComponentName(context, it.provider)).isNotEmpty() }) return
            val now = ZonedDateTime.now()
            val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            val at = next.toInstant().toEpochMilli()
            val delaySeconds = (at - now.toInstant().toEpochMilli() + 999) / 1000
            WorkQueue.enqueue<WidgetDayRefreshWorker>(context, "memory-widget-day-$at", delaySeconds = delaySeconds)
        }
    }
}
