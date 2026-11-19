package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun AppSingleChoice(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    SingleChoiceSegmentedButtonRow(modifier = modifier, space = 0.dp) {
        labels.forEachIndexed { index, label ->
            SegmentedButton(selected = index == selectedIndex, onClick = { onSelect(index) },
                enabled = enabled,
                shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                colors = SegmentedButtonDefaults.colors(
                    activeContainerColor = scheme.secondaryContainer,
                    activeContentColor = scheme.onSecondaryContainer,
                    inactiveContainerColor = scheme.surface,
                    inactiveContentColor = scheme.onSurfaceVariant,
                    activeBorderColor = Color.Transparent, inactiveBorderColor = Color.Transparent),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                icon = {}) {
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
