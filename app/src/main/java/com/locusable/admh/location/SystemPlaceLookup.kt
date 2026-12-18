package com.locusable.admh.location

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import com.locusable.admh.AppLanguage
import kotlin.coroutines.resume
import kotlinx.coroutines.*

internal class SystemPlaceLookup(private val context: Context) {
    private var nextLookup = 0L

    @Suppress("DEPRECATION")
    suspend fun lookup(fix: PositionFix, quality: PlaceAccuracy, now: Long): PlaceAddress? {
        if (now < nextLookup || !Geocoder.isPresent()) return null
        nextLookup = now + PLACE_LIFETIME
        val geocoder = Geocoder(context, AppLanguage.locale())
        val addresses = withTimeoutOrNull(4_000L) {
            if (Build.VERSION.SDK_INT >= 33) {
                suspendCancellableCoroutine<List<Address>> { continuation ->
                    geocoder.getFromLocation(fix.latitude, fix.longitude, 3, object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: List<Address>) = continuation.resume(addresses)
                        override fun onError(errorMessage: String?) = continuation.resume(emptyList())
                    })
                }
            } else runInterruptible(Dispatchers.IO) {
                geocoder.getFromLocation(fix.latitude, fix.longitude, 3).orEmpty()
            }
        } ?: return null
        val names = NearbyNames()
        val candidates = addresses.mapNotNull { address ->
            val distance = if (address.hasLatitude() && address.hasLongitude())
                fix.distanceTo(address.latitude, address.longitude) else null
            systemAddress(quality, distance, address.locality, address.adminArea, address.subAdminArea,
                address.subLocality, address.thoroughfare, address.premises, address.featureName)?.also {
                if (distance != null) names.add(it.venue, distance)
            }
        }
        val first = candidates.firstOrNull() ?: return null
        val closest = names.closest(40.0, maxOf(12.0, quality.meters * 0.6))
        return first.copy(venue = first.venue.takeIf { it == closest }.orEmpty())
    }
}

internal fun systemAddress(
    quality: PlaceAccuracy, distance: Double?, locality: String?, region: String?, county: String?,
    neighborhood: String?, street: String?, premises: String?, feature: String?,
): PlaceAddress? {
    if (!quality.precise || distance != null && distance > 1500) return null
    fun String?.name() = this?.trim()?.takeIf { it.length in 1..80 && it.none(Char::isISOControl) }.orEmpty()
    val parts = listOf(locality, county, region, neighborhood).map { it.name() }.filter(String::isNotEmpty).distinct()
    val city = parts.firstOrNull { it.endsWith("市") } ?: locality.name().ifBlank { return null }
    val remaining = parts.filter { it != city && it != region && it != "市辖区" }
    val township = remaining.firstOrNull { it.endsWith("街道") || it.endsWith("镇") || it.endsWith("乡") }
    val district = remaining.firstOrNull { it.endsWith("区") || it.endsWith("县") }
        ?: remaining.firstOrNull { it != township }.orEmpty()
    val road = street.name().takeIf { quality.road && (distance == null || distance <= 120) &&
        it !in parts && it.firstOrNull()?.isDigit() != true && !it.endsWith("号") }.orEmpty()
    val venue = if (quality.venue && distance != null && distance <= 40) {
        listOf(premises, feature).map { it.name() }.firstOrNull { name ->
            name.length >= 2 && name.any(Char::isLetter) && name !in parts && name != street &&
                !name.endsWith("号") && !name.contains(Regex("""\d+号|\d+室|\d+楼|^\d+\s"""))
        }.orEmpty()
    } else ""
    return PlaceAddress(city, district, if (quality.township) township.orEmpty() else "", road, venue)
}
