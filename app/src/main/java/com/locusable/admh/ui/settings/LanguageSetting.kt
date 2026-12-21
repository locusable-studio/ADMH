package com.locusable.admh.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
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
    val context = androidx.compose.ui.platform.LocalContext.current
    val selected = AppLanguage.selection().substringBefore(',').substringBefore('-')
    val choices = listOf("" to appText(R.string.system_language), "en" to "English", "zh" to "简体中文")
    val title = appText(R.string.language)
    val index = choices.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    var choosing by rememberSaveable { mutableStateOf(false) }
    SettingsRow(title, choices[index].second) { choosing = true }
    if (choosing) SettingsChoiceDialog(title, choices.map { it.second }, index, { choosing = false }) {
        context.saveSetting { AppLanguage.select(choices[it].first) }
    }
}

@Composable
internal fun SettingsChoiceDialog(
    title: String, labels: List<String>, selectedIndex: Int, dismiss: () -> Unit, onSelect: (Int) -> Unit,
) {
    AppDialog(
        title = title,
        onDismissRequest = dismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                labels.forEachIndexed { index, label ->
                    com.locusable.admh.ui.components.AppChoiceRow(label, index == selectedIndex) {
                        dismiss()
                        if (index != selectedIndex) onSelect(index)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = dismiss) { Text(appText(R.string.cancel)) } }
    )
}
