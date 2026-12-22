package com.locusable.admh.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo

internal val LocalCompactIme = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun AppDescription(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AppEmptyState(title: String, @DrawableRes icon: Int? = null,
    verticalPadding: Dp = if (icon == null) 28.dp else 0.dp) {
    val compact = LocalCompactIme.current
    val short = compact || LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 420.dp.roundToPx() }
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 0.dp else verticalPadding),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (icon != null && !short) {
            Box(Modifier.size(56.dp).background(colors.primaryContainer.copy(alpha = .62f), AppShapes.container),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), null, Modifier.size(26.dp), tint = colors.primary)
            }
        }
        Text(title, Modifier.widthIn(max = 280.dp), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading),
            color = colors.onSurfaceVariant)
    }
}

@Composable
internal fun AppSupportingText(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AppRetryButton(onRetry: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onRetry) {
        Text(com.locusable.admh.appText(com.locusable.admh.R.string.retry_action))
    }
}
