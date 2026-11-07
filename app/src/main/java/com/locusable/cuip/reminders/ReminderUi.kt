package com.locusable.cuip.reminders

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Composable
internal fun ReminderAccess(notifications: Boolean, exact: Boolean, onNotifications: () -> Unit, onExact: () -> Unit, showAll: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showAll || !notifications) Card(onClick = onNotifications, modifier = Modifier.fillMaxWidth()) {
            ListItem(
                headlineContent = { Text("提醒通知") },
                supportingContent = { Text(if (notifications) "已开启" else "未开启 · 无法接收通知") },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant))
        }
        if (android.os.Build.VERSION.SDK_INT >= 31 && (showAll || !exact)) Card(onClick = onExact, modifier = Modifier.fillMaxWidth()) {
            ListItem(
                headlineContent = { Text("准时提醒") },
                supportingContent = { Text(if (exact) "已允许" else "未允许 · 提醒可能延迟") },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant))
        }
    }
}
