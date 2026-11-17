package com.locusable.admh.ui.memory

import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppSingleChoice

@Composable
internal fun MemoryViewSwitch(topics: Boolean, onChange: (Boolean) -> Unit) {
    AppSingleChoice(listOf(appText(R.string.memory_view_topics), appText(R.string.memory_view_original)),
        selectedIndex = if (topics) 0 else 1, onSelect = { onChange(it == 0) }, modifier = Modifier.widthIn(max = 180.dp))
}
