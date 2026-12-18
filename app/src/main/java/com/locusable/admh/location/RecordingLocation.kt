package com.locusable.admh.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.locusable.admh.capture.AmbientRecorder
import kotlin.coroutines.resume
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.*

internal object LocationPreference {
    private val refresh = MutableStateFlow(0L)
    val changes = refresh.asStateFlow()
    fun refresh() { refresh.update { it + 1 } }
    private fun prefs(context: Context) = context.getSharedPreferences("recording-location", Context.MODE_PRIVATE)
    fun enabledAt(context: Context) = prefs(context).getLong("since", 0L)
    fun permitted(context: Context) = context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    fun precise(context: Context) = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    fun systemLookup(context: Context) = prefs(context).getBoolean("system-address", false)
    fun setSystemLookup(context: Context, allowed: Boolean) {
        prefs(context).edit { putBoolean("system-address", allowed) }
        refresh()
    }

    fun set(context: Context, enabled: Boolean) {
        val since = if (enabled && permitted(context)) System.currentTimeMillis() else 0L
        prefs(context).edit {
            putLong("since", since)
            if (since == 0L) remove("system-address")
        }
        refresh()
    }
}

internal class RecordingLocation(private val context: Context) {
    private data class Speech(val session: String, val start: Long)
    // The microphone can deliver its first speech window before the optional observer starts.
    @Volatile private var speech: Channel<Speech>? = Channel(Channel.CONFLATED)
    private val budget = LocationBudget()
    private val offline = OfflinePlaces { context.assets.open("nearby-places/$it") }
    private val system = SystemPlaceLookup(context)
    private val catalog by lazy { CityCatalog.get(context) }

    fun onSpeech(session: String, start: Long) {
        speech?.trySend(Speech(session, start))
    }

    suspend fun observe(promote: suspend (Boolean) -> Boolean) {
        try {
            combine(AmbientRecorder.state, LocationPreference.changes) { capture, _ ->
                when {
                    !capture.recording -> null
                    !LocationPreference.permitted(context) -> 0L
                    else -> LocationPreference.enabledAt(context)
                }
            }.distinctUntilChanged().collectLatest { since ->
                if (since == null) return@collectLatest
                if (since == 0L) {
                    speech = null
                    return@collectLatest
                }
                val manager = context.getSystemService(LocationManager::class.java) ?: return@collectLatest
                locationEnabled(manager).collectLatest mode@{ enabled ->
                    if (!enabled) {
                        speech = null
                        return@mode
                    }
                    while (!promote(true)) {
                        speech = null
                        LocationPreference.changes.drop(1).first()
                    }
                    try {
                        record(since, manager)
                    } finally {
                        withContext(NonCancellable) { promote(false) }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Location is optional even when the device refuses a foreground service type change.
        } finally {
            speech = null
        }
    }

    private fun locationEnabled(manager: LocationManager) = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                trySend(runCatching { manager.isLocationEnabled }.getOrDefault(false))
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(LocationManager.MODE_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        trySend(runCatching { manager.isLocationEnabled }.getOrDefault(false))
        awaitClose { context.unregisterReceiver(receiver) }
    }.distinctUntilChanged()

    private suspend fun record(since: Long, manager: LocationManager) {
        val history = PlaceHistory.get(context)
        fun active() = AmbientRecorder.state.value.recording && LocationPreference.enabledAt(context) == since &&
            LocationPreference.permitted(context) && manager.isLocationEnabled
        var last: RecordingPlace? = null
        var lastFix = -1L
        val events = speech ?: Channel(Channel.CONFLATED)
        speech = events
        budget.resume()
        try {
            for (event in events) {
                val now = SystemClock.elapsedRealtime()
                if (event.start < since || System.currentTimeMillis() - event.start !in 0..15_000L ||
                    !budget.check(now)) continue
                try {
                    if (!active()) continue
                    val covered = last?.covers(event.session, event.start) == true
                    val precise = LocationPreference.precise(context)
                    if (covered && !precise) continue
                    val fix = resolve(manager, now) ?: continue
                    if (covered && fix.elapsed <= lastFix) continue
                    val elapsed = SystemClock.elapsedRealtime()
                    val sample = fix.forSpeech(event.session, event.start, System.currentTimeMillis(), elapsed) { catalog.cities } ?: continue
                    val quality = PlaceAccuracy(fix.accuracy, elapsed - fix.elapsed, fix.speed, precise)
                    val address = resolveAddress(quality,
                        offline = { offline.resolve(fix, quality) },
                        allowed = { active() && LocationPreference.precise(context) && LocationPreference.systemLookup(context) },
                        online = { system.lookup(fix, quality, elapsed) })
                    currentCoroutineContext().ensureActive()
                    if (!active() || precise && !LocationPreference.precise(context)) continue
                    val place = sample.withAddress(address, catalog)
                    if (covered && last.start / PLACE_DAY != place.start / PLACE_DAY) {
                        history.finish(last, event.start)
                    }
                    history.add(place)
                    last = place
                    lastFix = fix.elapsed
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Leave the interval empty on provider, storage or keystore failure.
                }
            }
        } finally {
            speech = null
            events.cancel()
            last?.let { history.finish(it, System.currentTimeMillis()) }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolve(manager: LocationManager, now: Long): PositionFix? {
        fun Location.fix() = PositionFix(latitude, longitude, accuracy, elapsedRealtimeNanos / 1_000_000, speed)
        val cached = listOf(LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER).mapNotNull {
            runCatching { manager.getLastKnownLocation(it)?.fix() }.getOrNull()
        }
        return budget.resolve(now, cached) {
            if (!manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) return@resolve null
            withTimeoutOrNull(5_000L) {
                suspendCancellableCoroutine<PositionFix?> { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    val receive = java.util.function.Consumer<Location?> {
                        continuation.resume(it?.fix())
                    }
                    if (Build.VERSION.SDK_INT >= 31) {
                        val quality = if (LocationPreference.precise(context)) LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
                            else LocationRequest.QUALITY_LOW_POWER
                        val request = LocationRequest.Builder(0).setQuality(quality)
                            .setDurationMillis(5_000L).setMaxUpdates(1).build()
                        manager.getCurrentLocation(LocationManager.NETWORK_PROVIDER, request, signal, context.mainExecutor, receive)
                    } else manager.getCurrentLocation(LocationManager.NETWORK_PROVIDER, signal, context.mainExecutor, receive)
                }
            }
        }
    }
}
