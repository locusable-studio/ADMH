package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.draw.clip
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun AppSingleChoice(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val labelWidth = with(LocalDensity.current) {
        labels.maxOfOrNull { textMeasurer.measure(it, style = style, maxLines = 1).size.width.toDp() }
            ?: 0.dp
    }
    BoxWithConstraints(modifier) {
        if (maxWidth < (labelWidth + 28.dp) * labels.size) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                labels.forEachIndexed { index, label ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(AppShapes.control)
                            .selectable(index == selectedIndex, enabled, Role.RadioButton) { onSelect(index) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(selected = index == selectedIndex, onClick = null, enabled = enabled)
                        Text(label, style = style)
                    }
                }
            }
        } else {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth(), space = 0.dp) {
                labels.forEachIndexed { index, label ->
                    SegmentedButton(
                        selected = index == selectedIndex,
                        onClick = { onSelect(index) },
                        enabled = enabled,
                        shape = SegmentedButtonDefaults.itemShape(index, labels.size),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = scheme.secondaryContainer,
                            activeContentColor = scheme.onSecondaryContainer,
                            inactiveContainerColor = scheme.surfaceContainerLow,
                            inactiveContentColor = scheme.onSurfaceVariant,
                            activeBorderColor = Color.Transparent,
                            inactiveBorderColor = Color.Transparent,
                        ),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        icon = {},
                    ) {
                        Text(label, style = style)
                    }
                }
            }
        }
    }
}
