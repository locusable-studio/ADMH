package com.locusable.cuip.ui.cards

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.ui.settings.settingLabel

internal val recordColorNames = listOf("玫瑰", "杏色", "麦黄", "鼠尾草", "青绿", "雾蓝", "薰衣草", "珊瑚", "湖蓝", "丁香", "砂岩", "石墨")
private val lightTones = listOf(0xFFF8DDE3, 0xFFF8E0CE, 0xFFF2E8BF, 0xFFDDE9D5, 0xFFD0E9E2, 0xFFDCE6F7, 0xFFE9DFF5, 0xFFF5D5CA, 0xFFD1E8EF, 0xFFEDDAEB, 0xFFE8E0D4, 0xFFDEE2E6)
private val darkTones = listOf(0xFF52343D, 0xFF503D2E, 0xFF48422B, 0xFF344632, 0xFF2B4640, 0xFF334158, 0xFF453952, 0xFF513A32, 0xFF2C424B, 0xFF4A3547, 0xFF454034, 0xFF373F46)

@Composable
internal fun customRecordColor(index: Int): Color {
    return Color((if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) darkTones else lightTones)[index.coerceIn(1, recordColorNames.size) - 1])
}

@Composable
internal fun customRecordForeground(index: Int): Color {
    return if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xFFF8F3F5) else Color(0xFF241F23)
}

@Composable
internal fun RecordColorPicker(category: String, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
        (1..recordColorNames.size).forEach { index ->
            val foreground = recordForegroundColor(category, index)
            Box(Modifier.size(48.dp).clip(CircleShape)
                .selectable(selected == index, enabled = enabled, role = Role.RadioButton, onClick = { onSelect(index) })
                .semantics { contentDescription = settingLabel(recordColorNames[index - 1]) }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(20.dp).background(recordContainerColor(category, index), CircleShape)
                    .border(if (selected == index) 2.dp else 1.dp,
                        if (selected == index) foreground else foreground.copy(alpha = 0.25f), CircleShape),
                    contentAlignment = Alignment.Center) {
                    if (selected == index) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = foreground)
                }
            }
        }
    }
}

@Composable
internal fun RecordColorControl(category: String, selected: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth().requiredHeight(48.dp), contentAlignment = Alignment.CenterEnd) {
        val width by androidx.compose.animation.core.animateDpAsState(
            if (expanded) maxWidth else 40.dp,
            animationSpec = androidx.compose.animation.core.tween(180), label = "cardColorWidth")
        Surface(Modifier.width(width).height(48.dp), shape = MaterialTheme.shapes.extraLarge,
            color = if (expanded) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (expanded) Box(Modifier.weight(1f)) {
                    RecordColorPicker(category, selected, enabled) {
                        expanded = false
                        onSelect(it)
                    }
                } else Spacer(Modifier.weight(1f))
                IconButton(onClick = { expanded = !expanded }, enabled = enabled, modifier = Modifier.width(40.dp).testTag("record-color-toggle")) {
                    Box(Modifier.size(20.dp).background(recordContainerColor(category, selected), CircleShape)
                        .border(1.dp, recordForegroundColor(category, selected).copy(alpha = 0.5f), CircleShape)
                        .semantics { contentDescription = appText(R.string.change_card_color, settingLabel(recordColorNames[selected.coerceIn(1, recordColorNames.size) - 1])) })
                }
            }
        }
    }
}
