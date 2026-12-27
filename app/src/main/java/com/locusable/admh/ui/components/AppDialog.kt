package com.locusable.admh.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun compactSheetInput(): Boolean {
    val density = LocalDensity.current
    val available = LocalWindowInfo.current.containerSize.height - WindowInsets.ime.getBottom(density)
    return WindowInsets.isImeVisible && available < with(density) { 240.dp.roundToPx() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppDialog(
    title: String,
    onDismissRequest: () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    dismissible: Boolean = true,
    leadingButton: (@Composable () -> Unit)? = null,
) {
    val canDismiss by rememberUpdatedState(dismissible)
    val state = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { it != SheetValue.Hidden || canDismiss },
    )
    ModalBottomSheet(
        onDismissRequest = { if (canDismiss) onDismissRequest() },
        sheetState = state,
        sheetGesturesEnabled = dismissible,
        dragHandle = {
            if (!compactSheetInput()) BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline.copy(alpha = .5f))
        },
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        val compact = compactSheetInput()
        Column(modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = if (compact) 0.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!compact) Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            Box(Modifier.weight(1f, fill = false)) {
                ProvideTextStyle(MaterialTheme.typography.bodyMedium, content = text)
            }
            if (!compact) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                leadingButton?.invoke()
                FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    dismissButton?.invoke()
                    confirmButton()
                }
            }
        }
    }
}
