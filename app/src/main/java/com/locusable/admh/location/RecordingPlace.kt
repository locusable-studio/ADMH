package com.locusable.admh.location

import android.content.Context
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt

internal const val MINUTE = 60_000L
internal const val PLACE_LIFETIME = 10 * MINUTE

internal data class PositionFix(
    val latitude: Double, val longitude: Double, val accuracy: Float, val elapsed: Long, val speed: Float = 0f,
) {
    fun fresh(now: Long) = latitude in -90.0..90.0 && longitude in -180.0..180.0 &&
        accuracy > 0 && accuracy <= 5000 && elapsed >= 0 && now - elapsed in 0..3 * MINUTE

    fun coarse() = CoarsePoint((latitude * 100).roundToInt(), (longitude * 100).roundToInt())

    fun forSpeech(session: String, start: Long, wallNow: Long, now: Long, cities: () -> List<City>): RecordingPlace? {
        if (!fresh(now) || wallNow - start !in 0..20_000L) return null
        val point = coarse()
        return RecordingPlace(session, start, wallNow - (now - elapsed) + PLACE_LIFETIME, point, point.nearest(cities()))
    }
}

internal data class CoarsePoint(val lat: Int, val lon: Int) {
    fun nearest(cities: List<City>, radius: Double = 27.0): City? {
        val scale = cos(Math.toRadians(lat / 100.0))
        var best = radius * radius // Hundredths of a degree.
        var result: City? = null
        for (city in cities) {
            val dy = city.center.lat - lat
            if (abs(dy) > radius) continue
            val length = abs(city.center.lon - lon)
            val dx = min(length, 36000 - length) * scale
            val distance = dy * dy + dx * dx
            if (distance < best) {
                best = distance
                result = city
            }
        }
        return result
    }
}

internal data class City(val center: CoarsePoint, val name: String, val zh: String) {
    fun label(chinese: Boolean) = if (chinese && zh.isNotEmpty()) zh else name
    fun matches(query: String) = query.isBlank() || name.equals(query, true) ||
        (zh.isNotBlank() && zh.removeSuffix("市") == query.removeSuffix("市"))

    companion object {
        fun parse(line: String): City {
            val fields = line.split('\t')
            return City(CoarsePoint(fields[0].toInt(), fields[1].toInt()), fields[2], fields.getOrNull(3).orEmpty())
        }
    }
}

internal data class CityKey(val name: String, val center: CoarsePoint?)

internal class CityCatalog(lines: Sequence<String>) {
    private val shareable = hashSetOf<City>()
    val cities = lines.map { line ->
        City.parse(line).also { if (line.split('\t').getOrNull(4) == "city") shareable.add(it) }
    }.toList()
    private val byName = cities.flatMap { city ->
        listOf(city.name, city.zh).filter(String::isNotBlank).map { it.removeSuffix("市").lowercase() to city }
    }.groupBy({ it.first }, { it.second })

    fun named(point: CoarsePoint, name: String): City? {
        val candidates = byName[name.removeSuffix("市").lowercase()] ?: return null
        // A resolved administrative name is stronger evidence than proximity alone.
        return point.nearest(candidates, radius = 180.0)
    }

    fun identity(city: City): CityKey {
        val name = city.name.removeSuffix("市").lowercase()
        return CityKey(name, city.center.takeIf { city in byName[name].orEmpty() })
    }

    fun chatLabel(city: City, chinese: Boolean) = city.takeIf { it in shareable }?.label(chinese)

    companion object {
        private var catalog: CityCatalog? = null
        @Synchronized fun get(context: Context): CityCatalog = catalog ?: context.assets.open("nearby-cities.tsv")
            .bufferedReader().useLines { CityCatalog(it) }.also { catalog = it }
    }
}

internal data class RecordingPlace(
    val session: String, val start: Long, val end: Long, val point: CoarsePoint, val city: City?,
    val address: PlaceAddress? = null,
) {
    fun covers(sessionId: String, at: Long) = session == sessionId && at >= start && at < end

    fun label(chinese: Boolean): String? = address?.label() ?: city?.label(chinese)

    fun matches(query: String) = city?.matches(query) == true || address?.matches(query) == true
}

internal fun List<RecordingPlace>.atSource(session: String, startedAt: Long) =
    lastOrNull { it.covers(session, startedAt) }?.let { place ->
        val address = place.address
        if (address == null || startedAt - place.start < 2 * MINUTE) place
        else place.copy(address = address.copy(road = "", venue = ""))
    }

internal fun MutableList<RecordingPlace>.appendPlace(place: RecordingPlace) {
    val previous = lastOrNull()
    if (previous != null && previous.session == place.session && place.start in previous.start..previous.end) {
        if (previous.address == null && place.address == null && previous.point == place.point && previous.city == place.city) {
            this[lastIndex] = previous.copy(end = maxOf(previous.end, place.end))
            return
        }
        if (previous.start == place.start) removeAt(lastIndex)
        else this[lastIndex] = previous.copy(end = place.start)
    }
    add(place)
}

internal class LocationBudget {
    private var nextCheck = 0L
    private var nextRequest = 0L

    fun check(now: Long): Boolean {
        if (now < nextCheck) return false
        nextCheck = now + 2 * MINUTE
        return true
    }

    suspend fun resolve(now: Long, cached: List<PositionFix>, network: suspend () -> PositionFix?): PositionFix? {
        val fresh = cached.filter { it.fresh(now) }
        val latest = fresh.maxByOrNull { it.elapsed }
        if (latest != null) {
            return fresh.filter { latest.elapsed - it.elapsed <= 15_000 }
                .minWith(compareBy<PositionFix> { it.accuracy }.thenByDescending { it.elapsed })
        }
        if (now < nextRequest) return null
        nextRequest = now + PLACE_LIFETIME
        return network()
    }

    fun resume() { nextCheck = 0L }
}
