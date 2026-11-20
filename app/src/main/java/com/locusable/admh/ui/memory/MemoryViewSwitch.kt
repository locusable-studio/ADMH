package com.locusable.admh.ui.memory

import androidx.compose.runtime.Composable
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.AppSectionTabs

@Composable
internal fun MemoryViewSwitch(topics: Boolean, onChange: (Boolean) -> Unit) {
    AppSectionTabs(
        labels = listOf(appText(R.string.memory_view_overview), appText(R.string.memory_view_original)),
        selectedIndex = if (topics) 0 else 1,
        onSelect = { onChange(it == 0) },
    )
}
