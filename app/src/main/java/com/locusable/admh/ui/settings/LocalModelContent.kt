package com.locusable.admh.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.ui.components.*

@Composable
internal fun LocalModelContent(
    model: SettingsDestination, name: String, size: Long, ready: Boolean,
    progress: Long? = null, verifying: Boolean = false, error: String? = null,
    onDownload: () -> Unit, onCancel: () -> Unit,
) {
    val megabytes = kotlin.math.round(size / 1_000_000.0).toLong()
    val colors = MaterialTheme.colorScheme
    val action = when {
        ready -> R.string.local_model_downloaded
        verifying -> R.string.checking_model
        progress != null -> R.string.cancel
        error != null -> R.string.redownload
        else -> R.string.download_model
    }
    val supporting = MaterialTheme.typography.bodySmall
    val detailsHeight = with(LocalDensity.current) { supporting.lineHeight.toDp() * 2 + 2.dp }
    var showError by remember(error) { mutableStateOf(false) }
    if (showError && error != null) {
        AppDialog(appText(R.string.j_model_error), { showError = false },
            text = { SettingsDialogText(error) },
            confirmButton = { TextButton({ showError = false }) { Text(appText(R.string.close_capsules)) } })
    }
    @Composable
    fun ModelDetails(modifier: Modifier) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(36.dp).background(colors.primaryContainer, AppShapes.control),
                contentAlignment = Alignment.Center) {
                Icon(painterResource(model.icon), null, Modifier.size(20.dp), tint = colors.primary)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(appText(model.title), style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium, color = colors.onSurface)
                Box(Modifier.fillMaxWidth().height(detailsHeight), contentAlignment = Alignment.CenterStart) {
                    when {
                        verifying || progress != null -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (verifying) {
                                AppSupportingText(appText(R.string.checking_model))
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            } else if (progress != null) {
                                AppSupportingText("${progress / 1_000_000} / $megabytes MB")
                                LinearProgressIndicator(progress = { (progress.toFloat() / size).coerceIn(0f, 1f) },
                                    modifier = Modifier.fillMaxWidth())
                            }
                        }
                        error != null && !ready -> {
                            Row(Modifier.fillMaxSize().rowClick(label = appText(R.string.j_model_error)) { showError = true }
                                .semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                                Text(error, Modifier.weight(1f), style = supporting, color = colors.error,
                                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Icon(painterResource(R.drawable.ic_chevron), null, Modifier.size(16.dp), tint = colors.error)
                            }
                        }
                        else -> Column {
                            Text(name, style = supporting, color = colors.onSurfaceVariant, maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            AppSupportingText("$megabytes MB")
                        }
                    }
                }
            }
        }
    }
    @Composable
    fun ModelAction(modifier: Modifier) {
        Box(modifier.height(detailsHeight.coerceAtLeast(48.dp)), contentAlignment = Alignment.Center) {
            when {
                ready -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp), tint = colors.primary)
                    Text(appText(action), style = supporting, color = colors.primary)
                }
                verifying -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else -> FilledTonalButton(
                    onClick = if (progress != null) onCancel else onDownload,
                    modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                ) { Text(appText(action)) }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val actionWidth = 108.dp * scale
        if (maxWidth < 304.dp * scale) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModelDetails(Modifier.fillMaxWidth())
                ModelAction(Modifier.fillMaxWidth())
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ModelDetails(Modifier.weight(1f))
                ModelAction(Modifier.width(actionWidth))
            }
        }
    }
}

@Composable
internal fun LocalModelSurface(content: @Composable () -> Unit) {
    AppPanel { content() }
}
