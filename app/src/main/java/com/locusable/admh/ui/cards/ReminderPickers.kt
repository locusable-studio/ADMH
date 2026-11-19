package com.locusable.admh.ui.cards

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderDatePicker(initial: LocalDate, onDismiss: () -> Unit, onSelect: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = state.selectedDateMillis != null, onClick = {
                state.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
            }) { Text(appText(R.string.confirm_selection)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appText(R.string.cancel)) } },
    ) { DatePicker(state = state) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReminderTimePicker(initial: LocalTime, onDismiss: () -> Unit, onSelect: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initialHour = initial.hour, initialMinute = initial.minute,
        is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current))
    var useKeyboard by rememberSaveable { mutableStateOf(false) }
    val canShowDial = LocalConfiguration.current.screenHeightDp.dp > TimePickerDialogDefaults.MinHeightForTimePicker
    val displayMode = if (useKeyboard || !canShowDial) TimePickerDisplayMode.Input else TimePickerDisplayMode.Picker
    TimePickerDialog(
        onDismissRequest = onDismiss,
        title = { TimePickerDialogDefaults.Title(displayMode = displayMode) },
        modeToggleButton = {
            if (canShowDial) {
                TimePickerDialogDefaults.DisplayModeToggle(
                    onDisplayModeChange = { useKeyboard = !useKeyboard },
                    displayMode = displayMode,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = state.isInputValid,
                onClick = { onSelect(LocalTime.of(state.hour, state.minute)) },
            ) {
                Text(appText(R.string.confirm_selection))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(appText(R.string.cancel)) } },
    ) {
        if (displayMode == TimePickerDisplayMode.Picker) {
            TimePicker(state = state)
        } else {
            TimeInput(state = state)
        }
    }
}
