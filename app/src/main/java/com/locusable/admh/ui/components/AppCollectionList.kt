package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp

internal val CollectionCardPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)

@Composable
internal fun AppCollectionList(state: LazyListState, padding: PaddingValues,
    modifier: Modifier = Modifier, itemSpacing: androidx.compose.ui.unit.Dp = 12.dp, header: @Composable ColumnScope.() -> Unit,
    content: LazyListScope.() -> Unit) {
    val direction = LocalLayoutDirection.current
    val start = padding.calculateStartPadding(direction)
    val end = padding.calculateEndPadding(direction)
    Column(modifier.widthIn(max = 720.dp).fillMaxSize()) {
        Column(Modifier.fillMaxWidth().padding(start = start, end = end,
            top = padding.calculateTopPadding(), bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), content = header)
        LazyColumn(state = state, modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = start, end = end, bottom = padding.calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(itemSpacing), content = content)
    }
}
