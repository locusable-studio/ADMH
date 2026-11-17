package com.locusable.admh.ui.memory

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun MemoryViewSwitch(topics: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.clip(CircleShape).background(colors.surface).padding(4.dp).selectableGroup()) {
        listOf(true to R.string.memory_view_topics, false to R.string.memory_view_original).forEach { (value, label) ->
            val selected = topics == value
            Box(Modifier.clip(CircleShape)
                .background(if (selected) colors.secondaryContainer else colors.surface)
                .selectable(selected, role = Role.Tab, onClick = { onChange(value) })
                .padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(appText(label), style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}
