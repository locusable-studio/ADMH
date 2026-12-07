package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.components.searchHighlight
import com.locusable.admh.ui.settings.settingLabel

@Composable
internal fun LedgerCardContent(record: CardRecord) {
    val entry = record.ledgerEntry ?: return
    val supporting = ledgerSupportingText(record)
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(searchHighlight(settingLabel(entry.typeLabel)), style = MaterialTheme.typography.labelMedium, color = secondary)
            RecordCardValue(entry.amountLabel)
        }
        if (supporting.isNotBlank()) Text(searchHighlight(supporting), style = MaterialTheme.typography.bodyMedium, color = secondary)
        if (entry.people.isNotEmpty()) LedgerAssociation(R.drawable.ic_nav_profile, appText(R.string.people), entry.people.joinToString("、"))
        if (entry.items.isNotEmpty()) LedgerAssociation(R.drawable.ic_inventory, appText(R.string.related_items), entry.items.joinToString("、"))
    }
}

@Composable
private fun LedgerAssociation(icon: Int, label: String, value: String) {
    RecordCardField(value, MaterialTheme.typography.bodyMedium, recordForegroundColor()) {
        Icon(painterResource(icon), label, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
