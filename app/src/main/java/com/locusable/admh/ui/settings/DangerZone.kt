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
internal fun DangerZone(clearInProgress: Boolean, onClearConversation: suspend () -> Boolean, onAutomationEnabled: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmingEnable by remember { mutableStateOf(false) }
    var confirmingClear by remember { mutableStateOf(false) }
    val clearTitle = appText(R.string.clear_chat_history)
    val colors = MaterialTheme.colorScheme
    var autoApply by remember { mutableStateOf(JournalPermissions.autoApplyDangerous(context)) }
    SettingsGroup(appText(R.string.j_danger)) {
        OptionSwitch(appText(R.string.j_auto_apply),appText(R.string.j_auto_apply_info),autoApply) {
            if (it) confirmingEnable = true
            else {
                JournalPermissions.setAutoApplyDangerous(context, false)
                autoApply = false
            }
        }
        SettingsDivider()
        SettingsRow(clearTitle, enabled = !clearInProgress, titleColor = colors.error, navigates = false) { confirmingClear = true }
    }
    if (confirmingEnable) {
        val cancel = { confirmingEnable = false }
        AppDialog(
            title = appText(R.string.j_auto_apply_confirm),
            onDismissRequest = cancel,
            text = { SettingsDialogText(appText(R.string.j_auto_apply_warning)) },
            dismissButton = { TextButton(onClick = cancel) { Text(appText(R.string.cancel)) } },
            confirmButton = {
                Button(onClick = {
                    JournalPermissions.setAutoApplyDangerous(context, true)
                    onAutomationEnabled()
                    autoApply = true
                    confirmingEnable = false
                }, elevation = null, colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)) {
                    Text(appText(R.string.j_auto_apply_enable))
                }
            },
        )
    }
    if (confirmingClear) {
        AppDialog(
            title = appText(R.string.clear_chat_history_confirm),
            onDismissRequest = { confirmingClear = false },
            text = { SettingsDialogText(appText(R.string.clear_chat_history_warning)) },
            confirmButton = {
                Button(
                    enabled = !clearInProgress,
                    elevation = null,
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
