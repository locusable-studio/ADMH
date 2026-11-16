package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun LanguageSetting() {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    val selected = AppLanguage.selection().substringBefore(',').substringBefore('-')
    val choices = listOf("" to appText(R.string.system_language), "en" to "English", "zh" to "简体中文")
    SettingsRow(appText(R.string.language), choices.firstOrNull { it.first == selected }?.second ?: choices.first().second, R.drawable.ic_language) {
        choosing = true
    }
    if (choosing) AlertDialog(
        onDismissRequest = { choosing = false },
        title = { Text(appText(R.string.language)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                choices.forEachIndexed { index, (tag, label) ->
                    val shape = RoundedCornerShape(
                        topStart = if (index == 0) 24.dp else 4.dp,
                        topEnd = if (index == 0) 24.dp else 4.dp,
                        bottomStart = if (index == choices.lastIndex) 24.dp else 4.dp,
                        bottomEnd = if (index == choices.lastIndex) 24.dp else 4.dp)
                    Surface(shape = shape,
                        color = if (selected == tag) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = if (selected == tag) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().clip(shape)
                        .selectable(selected == tag, enabled = selected != tag, role = Role.RadioButton, onClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            choosing = false
                            AppLanguage.select(tag)
                        })) {
                        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            if (selected == tag) Icon(painterResource(R.drawable.ic_language_selected), null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(appText(R.string.cancel)) } }
    )
}
