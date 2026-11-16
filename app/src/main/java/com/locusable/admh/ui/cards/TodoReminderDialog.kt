package com.locusable.admh.ui.cards

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
    val zone = remember { ZoneId.systemDefault() }
    val initial = remember(record.id) { record.todoTime?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDateTime() } }
    var date by remember(record.id) { mutableStateOf(initial?.toLocalDate()) }
    var time by remember(record.id) { mutableStateOf(initial?.toLocalTime()?.withSecond(0)?.withNano(0)) }
    var picker by remember { mutableStateOf<android.app.Dialog?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var needsNotifications by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { picker?.dismiss() } }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(appText(R.string.todo_set_reminder)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(record.todoTitle)
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    picker?.dismiss()
                    val shown = date ?: java.time.LocalDate.now(zone)
                    picker = DatePickerDialog(context, { _, year, month, day ->
                        date = java.time.LocalDate.of(year, month + 1, day)
                        error = ""
                    }, shown.year, shown.monthValue - 1, shown.dayOfMonth).also { it.show() }
                }) { Text(date?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd", AppLanguage.locale())) ?: appText(R.string.todo_choose_date)) }
                OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                    picker?.dismiss()
                    val shown = time ?: java.time.LocalTime.now(zone).plusHours(1)
                    picker = TimePickerDialog(context, { _, hour, minute ->
                        time = java.time.LocalTime.of(hour, minute)
                        error = ""
                    }, shown.hour, shown.minute, android.text.format.DateFormat.is24HourFormat(context)).also { it.show() }
                }) { Text(time?.format(DateTimeFormatter.ofPattern("HH:mm", AppLanguage.locale())) ?: appText(R.string.todo_choose_time)) }
                if (record.todoTime != null || record.reminderState == "delivered") TextButton(enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), onClick = {
                        busy = true
                        error = ""
                        scope.launch {
                            try {
                                val saved = CardRepository.update(context, record.id, record.revision) { note ->
                                    com.locusable.admh.domain.card.TodoReminderActions.clear(note)
                                }
                                if (saved) { date = null; time = null; onDismiss() }
                                else error = appText(R.string.todo_reminder_save_failed)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { error = appText(R.string.todo_reminder_save_failed) }
                            finally { busy = false }
                        }
                    }) { Text(appText(R.string.todo_cancel_reminder)) }
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                if (needsNotifications) TextButton(onClick = {
                    context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, ReminderManager.CHANNEL))
                }) { Text(appText(R.string.open_settings)) }
            }
        },
        confirmButton = { TextButton(enabled = !busy && date != null && time != null, onClick = {
            val selected = (date ?: return@TextButton).atTime(time ?: return@TextButton)
            val at = selected.atZone(zone).toInstant().toEpochMilli()
            if (zone.rules.getValidOffsets(selected).isEmpty() || at <= System.currentTimeMillis()) {
                error = appText(R.string.todo_future_time)
                return@TextButton
            }
            ReminderManager.createChannel(context)
            needsNotifications = !ReminderManager.notificationsAllowed(context)
            if (needsNotifications) {
                error = appText(R.string.todo_notification_required)
                return@TextButton
            }
            busy = true
            scope.launch {
                try {
                    val saved = CardRepository.update(context, record.id, record.revision) { note ->
                        require(note.optString("category") == "todo" && !note.optBoolean("archived"))
                        require(at > System.currentTimeMillis())
                        note.put("reminderAt", at).put("reminderState", "scheduled")
                            .put("reminderText", record.todoTitle).put("zoneId", zone.id)
                    }
                    if (saved) onDismiss() else error = appText(R.string.todo_reminder_save_failed)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { error = appText(R.string.todo_reminder_save_failed) }
                finally { busy = false }
            }
        }) { Text(appText(if (busy) R.string.saving else R.string.todo_confirm_reminder)) } },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(appText(R.string.cancel)) } },
    )
}
