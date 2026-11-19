package com.locusable.admh.ui.memory

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoryViewSwitch(topics: Boolean, onChange: (Boolean) -> Unit) {
    val selectedIndex = if (topics) 0 else 1
    SecondaryTabRow(
        selectedTabIndex = selectedIndex,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.primary,
        indicator = {
            TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(selectedIndex, matchContentSize = true),
                width = 32.dp,
            )
        },
    ) {
        Tab(
            selected = topics,
            onClick = { onChange(true) },
            text = { Text(appText(R.string.memory_view_topics)) },
            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Tab(
            selected = !topics,
            onClick = { onChange(false) },
            text = { Text(appText(R.string.memory_view_original)) },
            unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
