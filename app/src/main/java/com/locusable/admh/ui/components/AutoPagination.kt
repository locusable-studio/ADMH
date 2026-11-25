package com.locusable.admh.ui.components

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first

internal fun shouldLoadNextPage(totalItems: Int, lastVisible: Int, threshold: Int = 4): Boolean =
    totalItems > 0 && lastVisible >= 0 && lastVisible >= totalItems - threshold

@Composable
internal fun AutoPagination(state: LazyListState, enabled: Boolean, pageKey: Any?, onLoad: () -> Unit) {
    val load by rememberUpdatedState(onLoad)
    LaunchedEffect(state, enabled, pageKey) {
        if (!enabled) return@LaunchedEffect
        withFrameNanos { }
        snapshotFlow {
            val layout = state.layoutInfo
            shouldLoadNextPage(layout.totalItemsCount, layout.visibleItemsInfo.lastOrNull()?.index ?: -1)
        }.first { it }
        load()
    }
}
