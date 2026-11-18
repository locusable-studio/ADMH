package com.locusable.admh.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.locusable.admh.MainActivity
import com.locusable.admh.R
import com.locusable.admh.appText

class MemoryRecoveryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!com.locusable.admh.data.AppStorage.available()) return
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!AmbientRecorder.requested(context) || AmbientRecorder.state.value.recording) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(CHANNEL,
            appText(R.string.memory_capture_label), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, NOTICE,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        manager.notify(NOTICE, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(appText(R.string.capture_resume_title))
            .setContentText(appText(R.string.capture_resume_message))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build())
    }

    companion object {
        private const val CHANNEL = "memory-recovery"
        private const val NOTICE = 4202
        internal fun dismiss(context: Context) {
            context.getSystemService(NotificationManager::class.java).cancel(NOTICE)
        }
    }
}
