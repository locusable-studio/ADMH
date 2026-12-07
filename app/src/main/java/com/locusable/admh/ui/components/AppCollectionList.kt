package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

internal val CollectionCardPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)

@Composable
internal fun CollectionCardMetadata(label: String?, time: String?, color: Color,
    hasSelfParticipation: Boolean = false, leading: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        leading?.invoke()
        if (!label.isNullOrBlank()) Text(label, Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium, color = color)
        else Spacer(Modifier.weight(1f))
        if (hasSelfParticipation) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer,
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer) {
                Text(appText(R.string.memory_self_participation), Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
        if (!time.isNullOrBlank()) Text(time, style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
internal fun AppCollectionList(state: LazyListState, padding: PaddingValues,
    modifier: Modifier = Modifier, itemSpacing: androidx.compose.ui.unit.Dp = 12.dp, header: @Composable ColumnScope.() -> Unit,
    scrollingHeader: (@Composable ColumnScope.() -> Unit)? = null,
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
            verticalArrangement = Arrangement.spacedBy(itemSpacing)) {
            if (scrollingHeader != null) item(key = "collection-header") {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp),
                    content = scrollingHeader)
            }
            content()
        }
    }
}
