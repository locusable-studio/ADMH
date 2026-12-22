package com.locusable.admh.ui.memory

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.locusable.admh.R
import com.locusable.admh.appText
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalEvents
import com.locusable.admh.data.session.SessionStore
import kotlinx.coroutines.CancellationException

@Composable
internal fun FactHistory(entry: JournalBlock) {
    val context = LocalContext.current
    var shown by rememberSaveable(entry.id) { mutableStateOf(false) }
    val facts by produceState<List<Pair<Long,String>>>(emptyList(),entry) {
        try {
            value = SessionStore.read(context) { db -> JournalEvents.history(db,entry.id) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { value = emptyList() }
    }
    if (facts.isEmpty() || facts.singleOrNull()?.second in listOf(entry.body,entry.title)) return
    TextButton(onClick={ shown=!shown }) {
        Text(appText(if (shown) R.string.j_fact_hide else R.string.j_fact_history))
    }
    if (shown) for ((at,text) in facts) {
        JournalMeta(formatClock(at) + " · " + text,Modifier.padding(bottom=8.dp))
    }
}
