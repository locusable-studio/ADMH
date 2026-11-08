package com.locusable.cuip

import android.text.format.DateFormat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.cuip.reminders.*
import java.util.Date
import java.util.TimeZone

@Composable
private fun options(): AssistantOptions {
    val context = LocalContext.current
    val revision by AssistantPreferences.revisions.collectAsState()
    return remember(context, revision) { AssistantPreferences.load(context) }
}

@Composable
internal fun VoiceOptions() {
    val context = LocalContext.current
    val value = options()
    OptionSwitch(appText(R.string.auto_record), "", value.autoRecord) {
        AssistantPreferences.save(context, value.copy(autoRecord = it))
    }
    OptionSwitch(appText(R.string.warm_model), appText(R.string.warm_description), value.warmSpeech) {
        AssistantPreferences.save(context, value.copy(warmSpeech = it))
    }
}

@Composable
private fun OptionSwitch(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().toggleable(value = checked, role = Role.Switch, onValueChange = onChange).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (description.isNotEmpty()) Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = checked, onCheckedChange = null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderOptions() {
    val context = LocalContext.current
    val value = options()
    var choosingDay by rememberSaveable { mutableStateOf(false) }
    var choosingTime by rememberSaveable { mutableStateOf(false) }
    val timeFormat = DateFormat.getTimeFormat(context).apply { timeZone = TimeZone.getTimeZone("UTC") }
    val timeLabel = timeFormat.format(Date(value.reminder.minuteOfDay * 60_000L))
    SettingsRow(appText(R.string.unspecified_date), settingLabel(value.reminder.day.label)) { choosingDay = true }
    SettingsRow(appText(R.string.unspecified_time), timeLabel) { choosingTime = true }
    if (choosingDay) AlertDialog(onDismissRequest = { choosingDay = false }, title = { Text(appText(R.string.default_date)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
            DefaultReminderDay.entries.forEach { day ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(value.reminder.day == day, role = Role.RadioButton,
                    onClick = { AssistantPreferences.save(context, value.copy(reminder = value.reminder.copy(day = day))); choosingDay = false }),
                    verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(value.reminder.day == day, onClick = null)
                    Text(settingLabel(day.label), Modifier.weight(1f))
                }
            }
        } }, confirmButton = { TextButton(onClick = { choosingDay = false }) { Text(appText(R.string.cancel)) } })
    if (choosingTime) {
        val time = value.reminder.time
        val state = rememberTimePickerState(time.hour, time.minute, DateFormat.is24HourFormat(context))

        TimePickerDialog(
            onDismissRequest = { choosingTime = false },
            title = { Text(appText(R.string.default_time)) },
            confirmButton = {
                TextButton(onClick = {
                    val current = AssistantPreferences.load(context)
                    AssistantPreferences.save(context, current.copy(
                        reminder = current.reminder.copy(minuteOfDay = state.hour * 60 + state.minute)
                    ))
                    choosingTime = false
                }) { Text(appText(R.string.save)) }
            },
            dismissButton = {
                TextButton(onClick = { choosingTime = false }) { Text(appText(R.string.cancel)) }
            }
        ) {
            val typography = MaterialTheme.typography
            val colors = MaterialTheme.colorScheme
            MaterialTheme(typography = typography.copy(
                displayLarge = typography.displaySmall.copy(fontFeatureSettings = "tnum")
            )) {
                TimePicker(
                    state = state,
                    colors = TimePickerDefaults.colors(
                        timeSelectorSelectedContainerColor = colors.surfaceContainerHighest,
                        timeSelectorSelectedContentColor = colors.onSurface,
                        timeSelectorContainerColor = Color.Transparent,
                        timeSelectorContentColor = colors.onSurfaceVariant
                    )
                )
            }
        }
    }
}
