package com.locusable.admh.reminders

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.application.reminders.ReminderDelivery
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.card.CardRecord
import kotlinx.coroutines.*
import com.locusable.admh.work.WorkQueue

object ReminderManager {
    const val CHANNEL = "todo_reminders"
    fun createChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL, appText(R.string.reminders), NotificationManager.IMPORTANCE_HIGH).apply {
            description = appText(R.string.reminder_channel_description)
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 500, 200, 500, 200, 1000)
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }
    fun notificationsAllowed(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            context.getSystemService(NotificationManager::class.java).getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    fun exactAllowed(context: Context) = Build.VERSION.SDK_INT < 31 || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun intent(context: Context, id: String, action: String, at: Long = 0): PendingIntent = PendingIntent.getBroadcast(context, 0,
        Intent(context, ReminderReceiver::class.java).setAction(action).setData(Uri.parse("admh://reminder/$id/$action"))
            .putExtra("id", id).putExtra("at", at), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun schedule(context: Context, record: CardRecord) {

        if (record.archived) {
            context.getSystemService(AlarmManager::class.java).cancel(intent(context, record.id, "ALARM"))
            NotificationManagerCompat.from(context).cancel(record.id, 1)
            return
        }

        val alarm = context.getSystemService(AlarmManager::class.java)
        val pending = intent(context, record.id, "ALARM", record.reminderAt ?: 0)
        alarm.cancel(pending)
        if (record.category != "todo" || record.reminderState != "scheduled" || record.reminderAt == null) {
            if (record.reminderState != "delivered") NotificationManagerCompat.from(context).cancel(record.id, 1)
            return
        }
        NotificationManagerCompat.from(context).cancel(record.id, 1)
        val at = maxOf(record.reminderAt, System.currentTimeMillis() + 1000)
        try {
            if (exactAllowed(context)) alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        } catch (_: SecurityException) {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }
    fun cancel(context: Context, id: String) {
        context.getSystemService(AlarmManager::class.java).cancel(intent(context, id, "ALARM"))
        NotificationManagerCompat.from(context).cancel(id, 1)
    }
    fun notify(context: Context, record: CardRecord): Boolean {
        createChannel(context)
        if (!notificationsAllowed(context)) return false
        val content = record.reminderTitle.ifBlank { record.text }
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).setData(Uri.parse("admh://record/${record.id}"))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder).setContentTitle(appText(R.string.reminder_title)).setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setAutoCancel(true)
            .setContentIntent(open)
            .build()
        return try { NotificationManagerCompat.from(context).notify(record.id, 1, notification); true }
        catch (_: SecurityException) { false }
    }
    suspend fun recover(context: Context) {
        createChannel(context)
        CardRepository.list(context).forEach {
            ReminderDelivery.reconcile(context, it.id)
        }
    }
}

class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!com.locusable.admh.data.AppStorage.available()) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val id = intent.getStringExtra("id") ?: return@launch
                val at = intent.getLongExtra("at", 0)
                if (intent.action == "ALARM") ReminderDelivery.deliver(context, id, at)
            } finally { pending.finish() }
        }
    }
}

class ReminderRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!com.locusable.admh.data.AppStorage.available()) return
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED,
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)) return
        ReminderRecoveryWorker.enqueue(context)
    }
}

class ReminderRecoveryWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!com.locusable.admh.data.AppStorage.available()) return Result.retry()
        return try {
            ReminderManager.recover(applicationContext)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        internal fun enqueue(context: Context) {
            WorkQueue.enqueue<ReminderRecoveryWorker>(context, "reminder-recovery")
        }
    }
}
