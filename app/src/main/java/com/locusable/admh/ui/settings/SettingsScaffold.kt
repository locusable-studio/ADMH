package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import com.locusable.admh.ui.components.LocalCompactIme

@Composable
internal fun compactSettingsWindow(): Boolean =
    LocalWindowInfo.current.containerSize.width <= with(LocalDensity.current) { 370.dp.roundToPx() }

internal val LocalPageBack = staticCompositionLocalOf<(() -> Unit)?> { null }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsScaffold(
    onBack: (() -> Unit)? = null,
    hasTabBar: Boolean = false,
    content: @Composable (PaddingValues) -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .imePadding().then(if (hasTabBar) Modifier else Modifier.navigationBarsPadding()),
        contentAlignment = Alignment.TopCenter,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalPageBack provides onBack,
        ) {
            BoxWithConstraints(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                val side = if (compactSettingsWindow()) 14.dp else 20.dp
                val compact = maxHeight < 180.dp && WindowInsets.isImeVisible
                CompositionLocalProvider(LocalCompactIme provides compact) {
                    content(PaddingValues(start = side, end = side, bottom = if (compact) 0.dp else 16.dp))
                }
            }
        }
    }
}

@Composable
internal fun SettingsPage(
    title: String,
    padding: PaddingValues,
    scroll: androidx.compose.foundation.ScrollState? = androidx.compose.foundation.rememberScrollState(),
    onBack: (() -> Unit)? = LocalPageBack.current,
    actions: (@Composable () -> Unit)? = null,
    fixedHeader: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    Column(
        Modifier.fillMaxSize().padding(
            start = padding.calculateStartPadding(direction),
            end = padding.calculateEndPadding(direction),
            top = padding.calculateTopPadding(),
        ),
    ) {
        SettingsPageTitle(title, onBack, actions = actions)
        if (fixedHeader != null && !LocalCompactIme.current) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), content = fixedHeader)
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).then(if (scroll == null) Modifier else Modifier.verticalScroll(scroll))
                .padding(top = 4.dp, bottom = padding.calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}
