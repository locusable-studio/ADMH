package com.locusable.admh.location

import kotlin.math.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class PlaceAddress(
    val city: String, val district: String = "", val township: String = "",
    val road: String = "", val venue: String = "",
) {
    fun label(): String {
        val area = if (city.any { it.code > 0x3000 }) city + district.removePrefix(city)
            else listOf(city, district).filter(String::isNotBlank).distinct().joinToString(", ")
        return listOf(area, township, road, venue).filter(String::isNotBlank).distinct().joinToString(" · ")
    }

    fun matches(query: String): Boolean {
        if (query.isBlank()) return true
        fun compact(value: String) = value.replace("·", "").replace(" ", "").lowercase()
        val text = compact(query)
        if (text.length < 2) return false
        val parts = listOf(city, district, township, road, venue).map(::compact)
        val firstTerm = query.trim().takeWhile { it != '·' && !it.isWhitespace() }.lowercase()
        val remaining = mutableSetOf(text)
        for ((index, part) in parts.withIndex()) {
            if (part.isEmpty()) continue
            for (suffix in remaining.toList()) {
                if (part.contains(suffix)) return true
                fun consume(prefix: String) {
                    if (prefix.isNotEmpty() && suffix.startsWith(prefix) && suffix.length - prefix.length >= 2) {
                        remaining.add(suffix.drop(prefix.length))
                    }
                }
                val short = if (index == 0) part.removeSuffix("市") else part
                if (short == part || firstTerm != short) consume(part)
                if (short != part) consume(short)
            }
        }
        return false
    }

    fun supplement(other: PlaceAddress?): PlaceAddress {
        if (other == null || city.removeSuffix("市") != other.city.removeSuffix("市") ||
            (district.isNotEmpty() && other.district.isNotEmpty() && district != other.district)) return this
        return copy(district = district.ifEmpty { other.district }, township = township.ifEmpty { other.township },
            road = road.ifEmpty { other.road }, venue = venue.ifEmpty { other.venue })
    }
}

internal data class PlaceAccuracy(val meters: Float, val age: Long, val speed: Float, val precise: Boolean) {
    val township get() = precise && meters <= 350 && age <= 2 * MINUTE
    val road get() = township && meters <= 100 && age <= MINUTE && speed <= 3f
    val venue get() = road && meters <= 40 && age <= 45_000 && speed <= 1.5f
    fun needsLookup(address: PlaceAddress?) = precise && meters <= 1000 &&
        (address == null || address.district.isEmpty() || township && address.township.isEmpty() ||
            road && address.road.isEmpty() || venue && address.venue.isEmpty())
}

internal fun PositionFix.distanceTo(lat: Double, lon: Double): Double {
    val dx = (longitude - lon) * cos(Math.toRadians(latitude))
    return hypot(latitude - lat, dx) * 111_320
}

internal suspend fun resolveAddress(
    quality: PlaceAccuracy, offline: () -> PlaceAddress?, allowed: () -> Boolean, online: suspend () -> PlaceAddress?,
): PlaceAddress? {
    val local = try { offline() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    currentCoroutineContext().ensureActive()
    if (!quality.needsLookup(local) || !allowed()) return local
    val extra = try { online() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    if (!allowed()) return local
    return local?.supplement(extra) ?: extra
}

internal fun RecordingPlace.withAddress(address: PlaceAddress?, catalog: CityCatalog): RecordingPlace {
    if (address == null) return this
    val resolved = catalog.named(point, address.city)
        ?: City(point, address.city, address.city)
    if (resolved == city && address == this.address) return this
    return copy(city = resolved, address = address)
}

internal class NearbyNames {
    private val distances = mutableMapOf<String, Double>()
    fun add(name: String, distance: Double) {
        if (name.isNotBlank()) distances[name] = min(distance, distances[name] ?: Double.MAX_VALUE)
    }
    fun closest(limit: Double, gap: Double): String {
        val ranked = distances.entries.sortedBy { it.value }
        val first = ranked.firstOrNull() ?: return ""
        if (first.value > limit || (ranked.size > 1 && ranked[1].value - first.value < gap)) return ""
        return first.key
    }
}
