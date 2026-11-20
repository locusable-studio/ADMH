package com.locusable.admh.reminders

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.locusable.admh.R
import com.locusable.admh.appText

@Composable
internal fun ReminderAccess(notifications: Boolean, exact: Boolean, onNotifications: () -> Unit, onExact: () -> Unit, showAll: Boolean = false) {
    if (showAll || !notifications) Card(onClick = onNotifications, modifier = Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(appText(R.string.notification_permission)) },
            trailingContent = { com.locusable.admh.ui.settings.SettingsChevron() },
            supportingContent = { Text(if (notifications) "已开启" else "未开启 · 无法接收通知") },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant))
    }
    if (android.os.Build.VERSION.SDK_INT >= 31 && (showAll || !exact)) Card(onClick = onExact, modifier = Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(appText(R.string.exact_permission)) },
            trailingContent = { com.locusable.admh.ui.settings.SettingsChevron() },
            supportingContent = { Text(if (exact) appText(R.string.allowed) else "未允许 · 提醒可能延迟") },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent, headlineColor = MaterialTheme.colorScheme.onSurface, supportingColor = MaterialTheme.colorScheme.onSurfaceVariant))
    }
}
