package com.locusable.admh.ui.memory

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.admh.R

internal data class TimelineHead(val id: String, val at: Long) {
    fun isNewerThan(seenId: String, seenAt: Long, contains: (String) -> Boolean) =
        id != seenId && (at > seenAt || at == seenAt && contains(seenId))
}

@Composable
private fun timelineJumpLabel(
    state: LazyListState, first: TimelineHead, hasSummary: Boolean, raw: Boolean,
    contains: (String) -> Boolean,
): Int? {
    val away by remember(state, hasSummary) {
        derivedStateOf { state.firstVisibleItemIndex > (if (hasSummary) 1 else 0) }
    }
    var seenId by rememberSaveable { mutableStateOf(first.id) }
    var seenAt by rememberSaveable { mutableLongStateOf(first.at) }
    val newer = first.isNewerThan(seenId, seenAt, contains)
    LaunchedEffect(away, first, newer) {
        if (!away || !newer) {
            seenId = first.id
            seenAt = first.at
        }
    }
    return when {
        !away -> null
        !newer -> R.string.j_back_to_top
        raw -> R.string.j_view_new_transcripts
        else -> R.string.j_view_new_entries
    }
}

@Composable
internal fun TimelineJump(
    state: LazyListState, first: TimelineHead?, hasSummary: Boolean, raw: Boolean, enabled: Boolean,
    height: MutableIntState, modifier: Modifier, contains: (String) -> Boolean,
) {
    if (first == null) return
    val label = timelineJumpLabel(state, first, hasSummary, raw, contains)
    val visible = enabled && label != null
    // Measure once and only place the button when it should be reachable.
    Layout(
        modifier = modifier.onSizeChanged { height.intValue = it.height }
            .then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
        content = { JumpButton(label ?: R.string.j_back_to_top) { state.requestScrollToItem(0) } },
    ) { children, constraints ->
        val button = children.single().measure(constraints)
        if (visible) layout(button.width, button.height) { button.place(0, 0) }
        else layout(0, 0) {}
    }
}

@Composable
private fun JumpButton(label: Int, onClick: () -> Unit) {
    val updated = label != R.string.j_back_to_top
    val colors = MaterialTheme.colorScheme
    FilledTonalButton(
        onClick = onClick,
        elevation = null,
        modifier = Modifier.padding(bottom = 6.dp).semantics { if (updated) liveRegion = LiveRegionMode.Polite },
        colors = if (updated) ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
        ) else ButtonDefaults.filledTonalButtonColors(),
        contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp).rotate(180f))
        Spacer(Modifier.width(6.dp))
        Text(stringResource(label), Modifier.animateContentSize())
    }
}
