package com.locusable.cuip

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val colorNames = listOf("默认色", "玫瑰", "杏色", "麦黄", "鼠尾草", "青绿", "雾蓝", "薰衣草")
private val lightTones = listOf(0xFFF8DDE3, 0xFFF8E0CE, 0xFFF2E8BF, 0xFFDDE9D5, 0xFFD0E9E2, 0xFFDCE6F7, 0xFFE9DFF5)
private val darkTones = listOf(0xFF52343D, 0xFF503D2E, 0xFF48422B, 0xFF344632, 0xFF2B4640, 0xFF334158, 0xFF453952)

@Composable
internal fun customRecordColor(index: Int): Color? {
    if (index !in 1..7) return null
    return Color((if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) darkTones else lightTones)[index - 1])
}

@Composable
internal fun customRecordForeground(index: Int): Color? = if (index in 1..7) {
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFFF8F3F5) else Color(0xFF241F23)
} else null

@Composable
internal fun RecordColorPicker(category: String, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        (0..7).forEach { index ->
            val foreground = recordForegroundColor(category, index)
            Box(Modifier.weight(1f).height(36.dp).clip(CircleShape)
                .selectable(selected == index, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(index) })
                .semantics { contentDescription = colorNames[index] }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(20.dp).background(recordContainerColor(category, index), CircleShape)
                    .border(if (selected == index) 2.dp else 1.dp,
                        if (selected == index) foreground else foreground.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (selected == index) Text("✓", color = foreground, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
