package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import com.locusable.admh.ui.components.AppDialog
import com.locusable.admh.ui.components.AppShapes

@Composable
internal fun LanguageSetting() {
    val selected = AppLanguage.selection().substringBefore(',').substringBefore('-')
    val choices = listOf("" to appText(R.string.system_language), "en" to "English", "zh" to "简体中文")
    SettingsChoice(
        title = appText(R.string.language),
        labels = choices.map { it.second },
        selectedIndex = choices.indexOfFirst { it.first == selected },
        icon = R.drawable.ic_language,
        onSelect = { AppLanguage.select(choices[it].first) },
    )
}

@Composable
internal fun SettingsChoice(title: String, labels: List<String>, selectedIndex: Int, icon: Int, enabled: Boolean = true,
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
    onSelect: (Int) -> Unit) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var choosing by rememberSaveable { mutableStateOf(false) }
    SettingsRow(title, labels.getOrElse(selectedIndex) { labels.first() }, icon, enabled = enabled, shape = shape) {
        choosing = true
    }
    if (choosing) AppDialog(
        title = title,
        onDismissRequest = { choosing = false },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                labels.forEachIndexed { index, label ->
                    val selected = index == selectedIndex
                    val shape = AppShapes.groupedItem(index, labels.size)
                    Surface(shape = shape,
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else settingsContainerColor(),
                        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().clip(shape)
                        .selectable(selected, enabled = !selected, role = Role.RadioButton, onClick = {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            choosing = false
                            onSelect(index)
                        })) {
                        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            if (selected) Icon(painterResource(R.drawable.ic_language_selected), null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(appText(R.string.cancel)) } }
    )
}
