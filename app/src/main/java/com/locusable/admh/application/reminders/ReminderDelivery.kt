package com.locusable.admh.application.reminders

import android.content.Context
import com.locusable.admh.data.RecordStorage.entry
import com.locusable.admh.data.RecordStorage.markChanged
import com.locusable.admh.data.RecordStorage.metadata
import com.locusable.admh.data.RecordStorage.mutex
import com.locusable.admh.data.RecordStorage.persist
import com.locusable.admh.data.RecordStorage.read
import com.locusable.admh.data.RecordStorage.sourceId
import com.locusable.admh.data.RecordStorage.validId
import com.locusable.admh.reminders.ReminderManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal object ReminderDelivery {
    suspend fun reconcile(context: Context, id: String) = withContext(Dispatchers.IO) {
        mutex.withLock { if (validId(id)) read(context, id)?.let { ReminderManager.schedule(context, it) } }
    }

    suspend fun deliver(context: Context, id: String, expectedAt: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!validId(id)) return@withLock
            val record = read(context, id) ?: return@withLock
            if (record.archived || record.category != "todo" || record.reminderState != "scheduled" || record.reminderAt != expectedAt || expectedAt > System.currentTimeMillis() + 1000) return@withLock
            if (!ReminderManager.notify(context, record)) return@withLock
            val root = metadata(context, id) ?: return@withLock
            val json = entry(root, id) ?: return@withLock
            json.put("reminderState", "delivered").put("revision", record.revision + 1)
            if (json !== root) root.put("revision", root.optInt("revision") + 1)
            persist(context, sourceId(id), root)
            markChanged(context, id)
        }
    }

}
