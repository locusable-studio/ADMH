package com.locusable.admh.ui.memory

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText

internal data class TimelineHead(val id: String, val at: Long) {
    fun isNewerThan(seenId: String, seenAt: Long, contains: (String) -> Boolean) =
        id != seenId && (at > seenAt || at == seenAt && contains(seenId))
}

@Composable
internal fun timelineJumpLabel(
    state: LazyListState, first: TimelineHead?, hasSummary: Boolean, raw: Boolean,
    contains: (String) -> Boolean,
): Int? {
    if (first == null) return null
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
internal fun TimelineJump(label: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val updated = label != R.string.j_back_to_top
    val colors = MaterialTheme.colorScheme
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.semantics { if (updated) liveRegion = LiveRegionMode.Polite },
        colors = if (updated) ButtonDefaults.filledTonalButtonColors(
            containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
        ) else ButtonDefaults.filledTonalButtonColors(),
        contentPadding = PaddingValues(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(18.dp).rotate(180f))
        Spacer(Modifier.width(6.dp))
        Text(appText(label), Modifier.animateContentSize())
    }
}
