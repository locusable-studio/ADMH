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

internal val LocalPageBack = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun SettingsScaffold(
    onBack: (() -> Unit)? = null,
    content: @Composable (PaddingValues) -> Unit,
) {
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .imePadding().navigationBarsPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        CompositionLocalProvider(
            LocalContentColor provides MaterialTheme.colorScheme.onSurface,
            LocalPageBack provides onBack,
        ) {
            Box(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                content(PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 12.dp))
            }
        }
    }
}

@Composable
internal fun SettingsPage(
    title: String,
    padding: PaddingValues,
    scroll: androidx.compose.foundation.ScrollState = androidx.compose.foundation.rememberScrollState(),
    onBack: (() -> Unit)? = LocalPageBack.current,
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
        SettingsPageTitle(title, onBack)
        if (fixedHeader != null) {
            Column(Modifier.fillMaxWidth().padding(top = 8.dp), content = fixedHeader)
        }
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll)
                .padding(top = 8.dp, bottom = padding.calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}
