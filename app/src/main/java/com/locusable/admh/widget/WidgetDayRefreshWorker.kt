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
        refreshJournalWidgets(applicationContext)
        schedule(applicationContext)
        return Result.success()
    }

    companion object {
        internal fun schedule(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            if (manager.getAppWidgetIds(ComponentName(context, JournalWidget::class.java)).isEmpty()) return
            val now = ZonedDateTime.now()
            val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            val at = next.toInstant().toEpochMilli()
            val delaySeconds = (at - now.toInstant().toEpochMilli() + 999) / 1000
            WorkQueue.enqueue<WidgetDayRefreshWorker>(context, "memory-widget-day-$at", delaySeconds = delaySeconds)
        }
    }
}
