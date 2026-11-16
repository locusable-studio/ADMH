package com.locusable.admh

import android.app.NotificationManager
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.application.reminders.ReminderDelivery
import com.locusable.admh.data.CardRepository
import com.locusable.admh.reminders.ReminderManager
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ReminderDeliveryTest {
    @Test fun realAlarmNotifiesWithoutManualActions() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveReminder") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue("Notifications must be enabled", ReminderManager.notificationsAllowed(context))
        val id = CardRepository.save(context, FloatArray(160) { 0.1f }, "待办提醒验证：喝一杯水")!!
        val manager = context.getSystemService(NotificationManager::class.java)
        try {
            val due = System.currentTimeMillis() + 5000
            CardRepository.update(context, id) {
                it.put("category", "todo").put("aiState", "ready").put("reminderText", "提醒验证：喝一杯水")
                    .put("reminderAt", due).put("reminderState", "scheduled")
            }
            withTimeout(30_000) { while (manager.activeNotifications.none { it.tag == id }) delay(200) }
            assertEquals("delivered", CardRepository.get(context, id)!!.reminderState)
            assertFalse(CardRepository.get(context, id)!!.archived)
            val revision = CardRepository.get(context, id)!!.revision
            ReminderDelivery.deliver(context, id, due)
            assertEquals(revision, CardRepository.get(context, id)!!.revision)
            ReminderManager.recover(context)
            val first = manager.activeNotifications.first { it.tag == id }.notification
            assertEquals(NotificationManager.IMPORTANCE_HIGH, manager.getNotificationChannel(first.channelId).importance)
            assertNotNull(manager.getNotificationChannel(first.channelId).sound)
            assertTrue(manager.getNotificationChannel(first.channelId).shouldVibrate())
            assertTrue(first.actions.isNullOrEmpty())
            CardRepository.delete(context, id)
            ReminderDelivery.deliver(context, id, due)
            assertFalse(manager.activeNotifications.any { it.tag == id })
        } finally { CardRepository.delete(context, id) }
    }
}
