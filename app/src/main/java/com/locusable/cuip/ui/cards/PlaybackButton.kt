package com.locusable.cuip.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.speech.*
import com.locusable.cuip.ui.common.AppIcon
import com.locusable.cuip.ui.common.durationLabel

@Composable
internal fun PlaybackButton(recording: CardRecord, playingId: String?, position: Int, loading: Boolean, onPlay: (CardRecord) -> Unit, enabled: Boolean = true, paused: Boolean = false) {
    val active = playingId == recording.id
    val elapsed = if (active && !loading) position.coerceIn(0, recording.durationMillis) else 0
    val progress = elapsed.toFloat() / recording.durationMillis.coerceAtLeast(1)
    TextButton(onClick = { onPlay(recording) }, enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).semantics {
            stateDescription = if (active) { if (loading) appText(R.string.loading) else if (paused) appText(R.string.paused) else appText(R.string.playing) } else appText(R.string.not_playing)
        },
        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
        Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
            if (active) CircularProgressIndicator(progress = { progress },
                modifier = Modifier.size(30.dp).clearAndSetSemantics { },
                color = LocalContentColor.current,
                trackColor = LocalContentColor.current.copy(alpha = 0.16f),
                strokeWidth = 2.dp)
            AppIcon(if (active && !paused) R.drawable.ic_pause else R.drawable.ic_play,
                if (active && !paused) { if (recording.archived) appText(R.string.pause) else appText(R.string.stop_playback) } else if (active) appText(R.string.resume) else appText(R.string.play))
        }
        Spacer(Modifier.width(8.dp))
        Text(if (active) durationLabel(elapsed) + " / " + durationLabel(recording.durationMillis) else durationLabel(recording.durationMillis),
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
    }
}
