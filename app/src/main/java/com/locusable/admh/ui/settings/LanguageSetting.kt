package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.admh.AppLanguage
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppDialog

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
    shape: androidx.compose.ui.graphics.Shape? = null,
    onSelect: (Int) -> Unit) {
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
                    com.locusable.admh.ui.components.AppChoiceRow(label, index == selectedIndex) {
                        choosing = false
                        if (index != selectedIndex) onSelect(index)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { choosing = false }) { Text(appText(R.string.cancel)) } }
    )
}
