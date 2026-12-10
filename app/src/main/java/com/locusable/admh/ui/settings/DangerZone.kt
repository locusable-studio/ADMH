package com.locusable.admh.ui.settings

import android.widget.Toast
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
import com.locusable.admh.data.session.SessionStore
import com.locusable.admh.data.settings.AgentExecutionPreferences
import com.locusable.admh.ui.components.AppDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class ExecutionOption(val title: Int, val description: Int, val confirmation: Int, val warning: Int) {
    DANGEROUS(R.string.dangerous_operations, R.string.dangerous_operations_hint, R.string.dangerous_operations_confirm,
        R.string.dangerous_operations_hint),
    AUTOMATIC(R.string.automatic_execution, R.string.automatic_execution_hint, R.string.automatic_execution_confirm,
        R.string.automatic_execution_warning),
}

@Composable
internal fun DangerZone(clearInProgress: Boolean, onClearConversation: suspend () -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dangerous by remember(context) { mutableStateOf(AgentExecutionPreferences.allowsDangerousOperations(context)) }
    var automatic by remember(context) { mutableStateOf(AgentExecutionPreferences.isAutomatic(context)) }
    var confirming by remember { mutableStateOf<ExecutionOption?>(null) }
    var confirmingClear by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val clearTitle = appText(R.string.clear_chat_history)
    fun set(option: ExecutionOption, enabled: Boolean) {
        saving = true
        scope.launch {
            try {
                when (option) {
                    ExecutionOption.DANGEROUS -> {
                        SessionStore.locked(context) { AgentExecutionPreferences.setDangerousOperations(context, enabled) }
                        dangerous = enabled
                    }
                    ExecutionOption.AUTOMATIC -> {
                        SessionStore.setAutomaticChatExecution(context, enabled)
                        automatic = enabled
                    }
                }
            } finally {
                saving = false
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val switches = SwitchDefaults.colors(checkedTrackColor = colors.error, checkedThumbColor = colors.onError)
    Column {
        Text(appText(R.string.settings_danger_zone),
            modifier = Modifier.padding(start = 16.dp, bottom = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = colors.error)
        SettingsGroup {
            for (option in ExecutionOption.entries) {
                OptionSwitch(appText(option.title), appText(option.description),
                    if (option == ExecutionOption.DANGEROUS) dangerous else automatic, enabled = !saving, colors = switches,
                ) { enabled ->
                    if (enabled) confirming = option else set(option, false)
                }
            }
            SettingsRow(clearTitle, enabled = !saving && !clearInProgress, titleColor = colors.error) { confirmingClear = true }
        }
    }
    if (confirmingClear) {
        AppDialog(
            title = appText(R.string.clear_chat_history_confirm),
            onDismissRequest = { confirmingClear = false },
            text = { Text(appText(R.string.clear_chat_history_warning)) },
            confirmButton = {
                TextButton(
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
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                ) { Text(clearTitle) }
            },
            dismissButton = { TextButton(onClick = { confirmingClear = false }) { Text(appText(R.string.cancel)) } },
        )
    }
    confirming?.let { option ->
        AppDialog(
            title = appText(option.confirmation),
            onDismissRequest = { confirming = null },
            text = { Text(appText(option.warning)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirming = null
                        set(option, true)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error),
                ) { Text(appText(R.string.agent_setting_enable)) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(appText(R.string.cancel)) } },
        )
    }
}
