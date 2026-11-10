package com.locusable.cuip.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.cuip.AppLanguage
import com.locusable.cuip.R
import com.locusable.cuip.appText

@Composable
internal fun LanguageSetting() {
    var choosing by rememberSaveable { mutableStateOf(false) }
    val selected = AppLanguage.selection().substringBefore(',').substringBefore('-')
    val choices = listOf("" to appText(R.string.system_language), "en" to "English", "zh" to "简体中文")
    SettingsRow(appText(R.string.language), choices.firstOrNull { it.first == selected }?.second ?: choices.first().second) {
        choosing = true
    }
    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(appText(R.string.language)) },
        text = {
            Column(Modifier.selectableGroup()) {
                choices.forEach { (tag, label) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .selectable(selected == tag, role = Role.RadioButton, onClick = {
                            choosing = false
                            AppLanguage.select(tag)
                        }).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected == tag, onClick = null)
                        Spacer(Modifier.width(16.dp))
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(appText(R.string.cancel)) } }
    )
}
