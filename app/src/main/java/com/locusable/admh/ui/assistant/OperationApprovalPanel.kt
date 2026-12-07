package com.locusable.admh.ui.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.conversation.OperationApproval
import com.locusable.admh.ui.components.AppShapes
import kotlinx.coroutines.delay

@Composable
internal fun OperationApprovalPanel(approval: OperationApproval, enabled: Boolean, maxListHeight: Dp, onDecision: (Boolean) -> Unit) {
    val expired by produceState(approval.expiresAt <= System.currentTimeMillis(), approval.expiresAt) {
        val remaining = approval.expiresAt - System.currentTimeMillis()
        value = remaining <= 0
        if (remaining > 0) {
            delay(remaining)
            value = true
        }
    }
    Card(
        Modifier.fillMaxWidth().testTag("operation-approval"),
        shape = AppShapes.container,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(appText(R.string.approval_title), style = MaterialTheme.typography.titleSmall)
            if (approval.changes.size > 1) {
                Text(appText(R.string.approval_batch_total, approval.changes.size), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = maxListHeight).testTag("operation-approval-changes"),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(approval.changes) { change -> Text(change, style = MaterialTheme.typography.bodyMedium) }
            }
            if (expired) Text(appText(R.string.approval_expired), style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                TextButton(onClick = { onDecision(false) }, enabled = enabled,
                    modifier = Modifier.testTag("operation-approval-cancel")) { Text(appText(R.string.cancel)) }
                Button(onClick = { onDecision(true) }, enabled = enabled && !expired, shape = AppShapes.control,
                    modifier = Modifier.testTag("operation-approval-apply")) {
                    Text(appText(R.string.approval_execute))
                }
            }
        }
    }
}
