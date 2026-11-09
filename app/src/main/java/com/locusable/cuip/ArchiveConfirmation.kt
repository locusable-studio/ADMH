package com.locusable.cuip

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

internal class ArchiveConfirmation {
    var active by mutableStateOf<String?>(null)
    var bounds by mutableStateOf<Rect?>(null)
    var origin = Offset.Zero
    var deadline by mutableLongStateOf(0L)
    fun cancel() { active = null; bounds = null }
}

internal fun Modifier.cancelArchiveOutside(state: ArchiveConfirmation) =
    onGloballyPositioned { state.origin = it.positionInRoot() }.pointerInput(state) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (state.active != null && state.bounds?.contains(down.position + state.origin) != true) state.cancel()
        }
    }

@Composable
internal fun ConfirmArchiveButton(
    id: String, label: String, enabled: Boolean, confirmation: ArchiveConfirmation? = null,
    iconSize: Dp = 24.dp,
    onArchive: () -> Unit
) {
    val state = confirmation ?: remember { ArchiveConfirmation() }
    var bounds by remember { mutableStateOf<Rect?>(null) }
    val armed = state.active == id
    LaunchedEffect(armed, state.deadline) {
        if (armed) {
            delay((state.deadline - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0))
            if (state.active == id) state.cancel()
        }
    }
    LaunchedEffect(enabled) { if (!enabled && state.active == id) state.cancel() }
    DisposableEffect(state, id) { onDispose { if (state.active == id) state.cancel() } }
    Box(Modifier.size(48.dp).onGloballyPositioned {
        bounds = it.boundsInRoot()
        if (state.active == id) state.bounds = bounds
    }) {
        IconButton(enabled = enabled, onClick = {
            val now = android.os.SystemClock.elapsedRealtime()
            if (state.active == id && now < state.deadline) {
                state.cancel()
                onArchive()
            } else {
                state.cancel()
                state.bounds = bounds
                state.deadline = now + 4000
                state.active = id
            }
        }, colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (armed) MaterialTheme.colorScheme.primary else LocalContentColor.current)) {
            Icon(
                painterResource(if (armed) R.drawable.ic_granted else R.drawable.ic_archive),
                if (armed) appText(if (id == "all") R.string.confirm_archive_all else R.string.confirm_archive) else label,
                Modifier.size(iconSize)
            )
        }
    }
}
