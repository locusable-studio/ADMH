package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.settings.FullAccessPreferences
import com.locusable.admh.ui.components.AppDialog

@Composable
internal fun DangerZone() {
    val context = LocalContext.current
    var fullAccess by remember(context) { mutableStateOf(FullAccessPreferences.enabled(context)) }
    var confirming by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Column {
        Text(appText(R.string.settings_danger_zone),
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = colors.error)
        SettingsGroup {
            OptionSwitch(appText(R.string.full_access), appText(R.string.full_access_hint), fullAccess,
                colors = SwitchDefaults.colors(checkedTrackColor = colors.error, checkedThumbColor = colors.onError),
            ) { enabled ->
                if (enabled) confirming = true
                else {
                    FullAccessPreferences.setEnabled(context, false)
                    fullAccess = false
                }
            }
        }
    }
    if (confirming) AppDialog(
        title = appText(R.string.full_access_confirm_title),
        onDismissRequest = { confirming = false },
        text = { Text(appText(R.string.full_access_hint)) },
        confirmButton = {
            TextButton(
                onClick = {
                    FullAccessPreferences.setEnabled(context, true)
                    fullAccess = true
                    confirming = false
                },
                colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
            ) { Text(appText(R.string.full_access_confirm_action)) }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text(appText(R.string.cancel)) } },
    )
}
