package com.locusable.admh.ui.settings

import android.widget.Toast
import com.locusable.admh.data.settings.JournalPermissions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun DangerZone(clearInProgress: Boolean, onClearConversation: suspend () -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmingEnable by remember { mutableStateOf(false) }
    var confirmingClear by remember { mutableStateOf(false) }
    val clearTitle = appText(R.string.clear_chat_history)
    val colors = MaterialTheme.colorScheme
    var destructive by remember { mutableStateOf(JournalPermissions.destructive(context)) }
    SettingsGroup {
        OptionSwitch(appText(R.string.j_unsafe),appText(R.string.j_unsafe_info),destructive) {
            if (it) confirmingEnable = true
            else {
                JournalPermissions.allowDestructive(context, false)
                destructive = false
            }
        }
    }
    com.locusable.admh.ui.components.Caption(appText(R.string.j_chat_data))
    SettingsGroup {
        SettingsRow(clearTitle, enabled = !clearInProgress, titleColor = colors.error, navigates = false) { confirmingClear = true }
    }
    if (confirmingEnable) {
        val cancel = { confirmingEnable = false }
        AppDialog(
            title = appText(R.string.j_unsafe_confirm),
            onDismissRequest = cancel,
            text = { Text(appText(R.string.j_unsafe_warning)) },
            dismissButton = { TextButton(onClick = cancel) { Text(appText(R.string.cancel)) } },
            confirmButton = {
                Button(onClick = {
                    JournalPermissions.allowDestructive(context, true)
                    destructive = true
                    confirmingEnable = false
                }, colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)) {
                    Text(appText(R.string.j_unsafe_enable))
                }
            },
        )
    }
    if (confirmingClear) {
        AppDialog(
            title = appText(R.string.clear_chat_history_confirm),
            onDismissRequest = { confirmingClear = false },
            text = { Text(appText(R.string.clear_chat_history_warning)) },
            confirmButton = {
                Button(
                    enabled = !clearInProgress,
                    onClick = {
                        confirmingClear = false
                        scope.launch {
                            try {
                                if (onClearConversation()) {
                                    Toast.makeText(context, appText(R.string.clear_chat_history_done), Toast.LENGTH_SHORT).show()
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                Toast.makeText(context, appText(R.string.delete_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
                ) { Text(clearTitle) }
            },
            dismissButton = { TextButton(onClick = { confirmingClear = false }) { Text(appText(R.string.cancel)) } },
        )
    }
}
