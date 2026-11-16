package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScaffold(
    bottomBar: (@Composable () -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit
) {
    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navigationInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val keyboardVisible = WindowInsets.isImeVisible
    val topFadeHeight = statusInset + 40.dp
    val background = MaterialTheme.colorScheme.surfaceContainer
    val padding = PaddingValues(start = 20.dp, end = 20.dp, top = topFadeHeight + 8.dp,
        bottom = if (bottomBar != null && !keyboardVisible) navigationInset + 96.dp else if (keyboardVisible) 16.dp else navigationInset + 16.dp)
    Box(Modifier.fillMaxSize().background(background).imePadding()) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { content(padding) }
        }
        if (bottomBar != null && !keyboardVisible) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(140.dp)
                .background(Brush.verticalGradient(0f to Color.Transparent,
                    0.7f to background.copy(alpha = 0.7f), 1f to background)))
        }
        Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(topFadeHeight)
            .background(Brush.verticalGradient(0f to background,
                0.3f to background.copy(alpha = 0.7f), 1f to Color.Transparent)))
        if (bottomBar != null && !keyboardVisible) {
            Box(Modifier.align(Alignment.BottomCenter)) { bottomBar() }
        }
    }
}
