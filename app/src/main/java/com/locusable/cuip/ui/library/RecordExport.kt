package com.locusable.cuip.ui.library

import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.locusable.cuip.R
import com.locusable.cuip.appText
import com.locusable.cuip.data.CardRepository
import com.locusable.cuip.ui.settings.SettingsRow
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*

internal enum class ExportPhase { IDLE, PREPARING, PACKING, SAVING, CANCELLING }
internal data class ExportStatus(
    val phase: ExportPhase = ExportPhase.IDLE,
    val completed: Int = 0,
    val total: Int = 0,
    val message: String? = null
) {
    val busy get() = phase != ExportPhase.IDLE
    val title get() = when (phase) {
        ExportPhase.IDLE -> appText(R.string.export_all)
        ExportPhase.PREPARING -> appText(R.string.export_preparing)
        ExportPhase.PACKING -> appText(R.string.export_progress, completed, total)
        ExportPhase.SAVING -> appText(R.string.export_saving)
        ExportPhase.CANCELLING -> appText(R.string.export_cancelling)
    }
}

internal class RecordExportViewModel(application: Application) : AndroidViewModel(application) {
    var status by mutableStateOf(ExportStatus())
        private set
    private var job: Job? = null

    fun unavailable() { status = ExportStatus(message = appText(R.string.export_unavailable)) }
    fun cancel() {
        if (!status.busy || status.phase == ExportPhase.CANCELLING) return
        status = status.copy(phase = ExportPhase.CANCELLING)
        job?.cancel()
    }

    fun export(uri: Uri) {
        if (status.busy) return
        status = ExportStatus(ExportPhase.PREPARING)
        job = viewModelScope.launch {
            val context = getApplication<Application>()
            var result = appText(R.string.export_failed)
            try {
                val count = withContext(Dispatchers.IO) {
                    val temporary = File.createTempFile("record-export-", ".zip", context.cacheDir)
                    try {
                        val count = temporary.outputStream().use { output ->
                            CardRepository.exportAll(context, output) { completed, total ->
                                withContext(Dispatchers.Main) { status = ExportStatus(ExportPhase.PACKING, completed, total) }
                            }
                        }
                        withContext(Dispatchers.Main) { status = status.copy(phase = ExportPhase.SAVING) }
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")) { appText(R.string.export_open_failed) }.use { output ->
                            temporary.inputStream().use { input ->
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                while (true) {
                                    ensureActive()
                                    val size = input.read(buffer)
                                    if (size < 0) break
                                    output.write(buffer, 0, size)
                                }
                            }
                        }
                        count
                    } finally { temporary.delete() }
                }
                result = appText(R.string.export_done, count)
            } catch (error: CancellationException) {
                result = appText(R.string.export_cancelled)
                if (!removeIncomplete(uri)) result += appText(R.string.export_incomplete)
                throw error
            } catch (_: Exception) {
                if (!removeIncomplete(uri)) result += appText(R.string.export_incomplete_possible)
            } finally {
                status = ExportStatus(message = result)
            }
        }
    }

    private suspend fun removeIncomplete(uri: Uri): Boolean = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { DocumentsContract.deleteDocument(getApplication<Application>().contentResolver, uri) }.getOrDefault(false)
    }
}

internal data class RecordExportAction(val status: ExportStatus, val launch: () -> Unit, val cancel: () -> Unit)

@Composable
internal fun RecordExportRow(action: RecordExportAction) {
    val state = action.status
    if (!state.busy) {
        SettingsRow(appText(R.string.export_all), state.message ?: appText(R.string.export_summary), R.drawable.ic_export, onClick = action.launch)
    } else {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(4.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(state.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = action.cancel, enabled = state.phase != ExportPhase.CANCELLING) { Text(appText(R.string.cancel)) }
                }
                if (state.phase == ExportPhase.PACKING && state.total > 0) {
                    LinearProgressIndicator(progress = { state.completed.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (state.phase == ExportPhase.SAVING) appText(R.string.export_writing) else appText(R.string.export_contents),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun rememberRecordExport(): RecordExportAction {
    val activity = LocalActivity.current as ComponentActivity
    val model = remember(activity) { ViewModelProvider(activity)[RecordExportViewModel::class.java] }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri?.let(model::export)
    }
    return RecordExportAction(model.status, launch = {
        try {
            launcher.launch("${appText(R.string.app_name)}-records-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.zip")
        } catch (_: android.content.ActivityNotFoundException) { model.unavailable() }
    }, cancel = model::cancel)
}
