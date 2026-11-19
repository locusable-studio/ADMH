package com.locusable.admh.ui.cards

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.domain.card.CardRecord
import com.locusable.admh.ui.settings.settingLabel

@Composable
internal fun LedgerCardContent(record: CardRecord) {
    val entry = record.ledgerEntry ?: return
    val foreground = recordForegroundColor()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                Text(com.locusable.admh.ui.components.searchHighlight(settingLabel(entry.typeLabel)),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(com.locusable.admh.ui.components.searchHighlight(entry.amountLabel),
                    style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                    fontWeight = FontWeight.Medium, color = foreground)
            }
            if (entry.people.isNotEmpty()) LedgerAssociation(R.drawable.ic_nav_profile, appText(R.string.people), entry.people.joinToString("、"))
            if (entry.items.isNotEmpty()) LedgerAssociation(R.drawable.ic_inventory, appText(R.string.related_items), entry.items.joinToString("、"))
        }
        val supporting = ledgerSupportingText(record)
        if (supporting.isNotBlank()) Text(com.locusable.admh.ui.components.searchHighlight(supporting), style = MaterialTheme.typography.bodyMedium, color = foreground.copy(alpha = 0.75f))
    }
}

@Composable
private fun LedgerAssociation(icon: Int, label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(painterResource(icon), label, Modifier.size(18.dp))
        Text(com.locusable.admh.ui.components.searchHighlight(value), style = MaterialTheme.typography.bodyMedium)
    }
}
