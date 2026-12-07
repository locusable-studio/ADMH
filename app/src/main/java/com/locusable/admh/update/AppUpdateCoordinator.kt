package com.locusable.admh.update

import android.content.Context
import androidx.annotation.StringRes
import androidx.core.content.edit
import com.locusable.admh.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.time.LocalDate

internal sealed interface UpdateStatus {
    data object Checking : UpdateStatus
    data object Verifying : UpdateStatus
    data object Authorizing : UpdateStatus
    data class Available(val release: ReleaseUpdate, val cached: Boolean) : UpdateStatus
    data class Downloading(val percent: Int) : UpdateStatus
    data class Install(val apk: String) : UpdateStatus
    data class Permission(val apk: String, val denied: Boolean) : UpdateStatus
    data class Notice(@get:StringRes val message: Int) : UpdateStatus
}

internal class AppUpdateCoordinator(
    context: Context,
    private val client: ReleaseUpdateClient = ReleaseUpdateClient(context),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
) {
    private val preferences = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)
    private val mutableStatus = MutableStateFlow<UpdateStatus?>(null)
    val status = mutableStatus.asStateFlow()
    private val resumedHosts = LinkedHashSet<Any>()
    private val mutableHost = MutableStateFlow<Any?>(null)
    val host = mutableHost.asStateFlow()
    private var prepared = false
    private var job: Job? = null
    private var request: UpdateRequest? = null

    fun resumeHost(token: Any, focused: Boolean, waitingForPermission: Boolean) {
        resumedHosts.add(token)
        if (focused || mutableHost.value == null) mutableHost.value = token
        if (!waitingForPermission) check()
    }

    fun focusHost(token: Any) {
        if (token in resumedHosts) mutableHost.value = token
    }

    fun pauseHost(token: Any) {
        resumedHosts.remove(token)
        if (mutableHost.value === token) mutableHost.value = resumedHosts.lastOrNull()
    }

    fun check(manual: Boolean = false) {
        if (mutableStatus.value != null) return
        val day = LocalDate.now().toEpochDay()
        val checkedToday = preferences.getLong("checked_day", Long.MIN_VALUE) == day
        if (!manual && prepared && checkedToday) return
        if (manual) mutableStatus.value = UpdateStatus.Checking
        if (request != null) return
        runOperation(onFailure = {
            preferences.edit { putLong("checked_day", day) }
            showCheckResult(UpdateStatus.Notice(R.string.update_check_failed))
        }) { work ->
            val previousCode = preferences.getLong("cache_version", 0L)
            val (installedCode, supported) = runInterruptible(Dispatchers.IO) {
                val code = client.installedCode()
                client.pruneCache(clear = previousCode in 1 until code)
                code to client.supportsOfficialUpdates()
            }
            prepared = true
            preferences.edit { putLong("cache_version", installedCode) }
            if (!supported) {
                preferences.edit { putLong("checked_day", day); remove("offer") }
                showCheckResult(UpdateStatus.Notice(R.string.update_unsupported_build))
                return@runOperation
            }
            val saved = preferences.getString("offer", null)?.let { runCatching { ReleaseUpdate.restore(it) }.getOrNull() }
                ?.takeIf { it.versionCode > installedCode }
            val manualCheck = mutableStatus.value == UpdateStatus.Checking
            if (!manualCheck && checkedToday && saved == null) {
                preferences.edit { remove("offer") }
                return@runOperation
            }
            val result = runInterruptible(Dispatchers.IO) {
                val release = if (!manualCheck && saved != null) saved else client.latest(work)
                when {
                    release == null -> UpdateStatus.Notice(R.string.update_not_published)
                    release.versionCode <= installedCode -> UpdateStatus.Notice(R.string.update_current)
                    else -> UpdateStatus.Available(release, client.hasCachedApk(release))
                }
            }
            preferences.edit {
                putLong("checked_day", day)
                if (result is UpdateStatus.Available) putString("offer", result.release.toJson()) else remove("offer")
            }
            showCheckResult(result)
        }
    }

    private fun showCheckResult(result: UpdateStatus) {
        mutableStatus.value = result.takeIf { it is UpdateStatus.Available || mutableStatus.value == UpdateStatus.Checking }
    }

    fun accept(update: UpdateStatus.Available) {
        if (mutableStatus.value != update) return
        preferences.edit { remove("offer") }
        mutableStatus.value = if (update.cached) UpdateStatus.Verifying else UpdateStatus.Downloading(0)
        runOperation(onFailure = { notice(R.string.update_download_failed) }) { work ->
            val apk = runInterruptible(Dispatchers.IO) {
                if (update.cached) client.cachedApk(update.release, work)
                else client.download(update.release, work) { percent ->
                    scope.launch {
                        if (request === work && mutableStatus.value is UpdateStatus.Downloading) {
                            mutableStatus.value = UpdateStatus.Downloading(percent)
                        }
                    }
                }
            }
            if (apk == null) {
                preferences.edit { putString("offer", update.release.toJson()) }
                mutableStatus.value = update.copy(cached = false)
            } else {
                mutableStatus.value = UpdateStatus.Install(apk.name)
            }
        }
    }

    private fun runOperation(onFailure: () -> Unit, block: suspend (UpdateRequest) -> Unit) {
        val work = UpdateRequest()
        request = work
        job = scope.launch {
            try {
                block(work)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ensureActive()
                onFailure()
            } finally {
                if (request === work) {
                    request = null
                    job = null
                }
            }
        }
    }

    fun dismiss() {
        if (mutableStatus.value is UpdateStatus.Available) preferences.edit { remove("offer") }
        cancelOperation()
        mutableStatus.value = null
    }

    private fun cancelOperation() {
        val connection = request?.cancel()
        request = null
        job?.cancel()
        job = null
        if (connection != null) scope.launch(Dispatchers.IO) { connection.disconnect() }
    }

    fun openPermissionSettings(apk: String): Boolean {
        if ((mutableStatus.value as? UpdateStatus.Permission)?.apk != apk) return false
        mutableStatus.value = UpdateStatus.Authorizing
        return true
    }

    fun permissionRequired(apk: String) {
        mutableStatus.value = UpdateStatus.Permission(apk, denied = false)
    }

    fun permissionResult(apk: String, allowed: Boolean) {
        cancelOperation()
        mutableStatus.value = if (allowed) UpdateStatus.Install(apk) else UpdateStatus.Permission(apk, denied = true)
    }

    fun installFile(name: String): File? = client.installFile(name)

    fun notice(@StringRes message: Int) {
        mutableStatus.value = UpdateStatus.Notice(message)
    }
}
