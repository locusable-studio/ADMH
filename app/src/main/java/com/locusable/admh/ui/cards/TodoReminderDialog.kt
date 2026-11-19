package com.locusable.admh.ui.cards

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import com.locusable.admh.ui.components.AppShapes
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.CardRepository
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.reminders.ReminderManager
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TodoReminderDialog(record: CardRecord, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var updateFailed by remember { mutableStateOf(false) }
    val zone = remember { ZoneId.systemDefault() }
    val initial = remember(record.id) { record.todoTime?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() } }
    var date by remember(record.id) { mutableStateOf(initial?.toLocalDate()) }
    var time by remember(record.id) { mutableStateOf(initial?.toLocalTime()?.withSecond(0)?.withNano(0)) }
    var picker by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var needsNotifications by remember { mutableStateOf(false) }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (needsNotifications && ReminderManager.notificationsAllowed(context)) needsNotifications = false
    }

    val selectedTime = date?.let { day -> time?.let(day::atTime) }
    val canSave = selectedTime != null && zone.rules.getValidOffsets(selectedTime).isNotEmpty() &&
        selectedTime.atZone(zone).toInstant().toEpochMilli() > System.currentTimeMillis()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        shape = AppShapes.container,
        title = { Text(appText(R.string.todo_set_reminder)) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(record.todoTitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ReminderTimeRow(label = appText(R.string.todo_date), value = date?.format(DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(AppLanguage.locale())) ?: appText(R.string.todo_choose_date), index = 0, enabled = !busy, onClick = {
                    picker = "date"
                })
                ReminderTimeRow(label = appText(R.string.todo_time), value = time?.format(DateTimeFormatter.ofPattern("HH:mm", AppLanguage.locale())) ?: appText(R.string.todo_choose_time), index = 1, enabled = !busy, onClick = {
                    picker = "time"
                })
                }
                if (record.todoTime != null || record.reminderState == "delivered") TextButton(enabled = !busy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val saved = CardRepository.update(context, record.id, record.revision) { note ->
                                    com.locusable.admh.domain.card.TodoReminderActions.clear(note)
                                }
                                if (saved) { date = null; time = null; onDismiss() } else updateFailed = true
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { updateFailed = true }
                            finally { busy = false }
                        }
                    }) { Text(appText(R.string.todo_cancel_reminder)) }
                if (updateFailed) Text(appText(R.string.reminder_update_failed), color = MaterialTheme.colorScheme.error)
                if (needsNotifications) {
                    Text(appText(R.string.todo_notification_required), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = {
                        com.locusable.admh.ui.settings.openReminderNotificationAccess(context)
                    }) { Text(appText(R.string.open_settings)) }
                }
            }
        },
        confirmButton = {
                TextButton(enabled = !busy && canSave, onClick = {
                    val selected = (date ?: return@TextButton).atTime(time ?: return@TextButton)
                    val at = selected.atZone(zone).toInstant().toEpochMilli()
                    if (zone.rules.getValidOffsets(selected).isEmpty() || at <= System.currentTimeMillis()) {
                        return@TextButton
                    }
                    ReminderManager.createChannel(context)
                    needsNotifications = !ReminderManager.notificationsAllowed(context)
                    if (needsNotifications) {
                        return@TextButton
                    }
                    busy = true
                    scope.launch {
                        try {
                            val saved = CardRepository.update(context, record.id, record.revision) { note ->
                                require(note.optString("category") == "todo" && !note.optBoolean("archived"))
                                require(note.optString("reminderState") !in setOf("done", "completed"))
                                require(at > System.currentTimeMillis())
                                note.put("reminderAt", at).put("reminderState", "scheduled")
                                    .put("reminderText", record.todoTitle).put("zoneId", zone.id)
                            }
                            if (saved) onDismiss() else updateFailed = true
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { updateFailed = true }
                        finally { busy = false }
                    }
                }) { Text(appText(if (busy) R.string.saving else R.string.save)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(appText(R.string.cancel)) } },
    )
    if (picker == "date") ReminderDatePicker(date ?: java.time.LocalDate.now(zone),
        onDismiss = { picker = null }, onSelect = { date = it; picker = null })
    if (picker == "time") ReminderTimePicker(time ?: java.time.LocalTime.now(zone).plusHours(1),
        onDismiss = { picker = null }, onSelect = { time = it; picker = null })
}

@Composable
private fun ReminderTimeRow(label: String, value: String, index: Int, enabled: Boolean, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        shape = AppShapes.groupedItem(index, 2), color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodyLarge)
            }
            com.locusable.admh.ui.common.AppIcon(R.drawable.ic_chevron)
        }
    }
}
