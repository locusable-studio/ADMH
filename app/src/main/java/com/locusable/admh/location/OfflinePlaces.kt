package com.locusable.admh.location

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.*

internal class OfflinePlaces(private val open: (String) -> InputStream) {
    private class Part(fields: List<String>) {
        val type = fields[0]
        val name = fields[1]
        val x = fields[2].toInt()..fields[4].toInt()
        val y = fields[3].toInt()..fields[5].toInt()
        val offset = fields[6].toLong()
        val size = fields[7].toInt()
    }
    private val parts by lazy {
        open("index.tsv").bufferedReader().useLines { lines -> lines.map { Part(it.split('\t')) }.toList() }
    }

    fun resolve(fix: PositionFix, accuracy: PlaceAccuracy): PlaceAddress? {
        val x = (fix.longitude * 100000).roundToInt()
        val y = (fix.latitude * 100000).roundToInt()
        val matches = parts.filter { part ->
            x in part.x && y in part.y && when (part.type) {
                "L" -> accuracy.road
                "8" -> accuracy.township
                else -> true
            }
        }
        if (matches.isEmpty()) return null
        val areas = mutableMapOf<String, MutableSet<String>>()
        val roads = NearbyNames()
        val venues = NearbyNames()
        val projection = Projection(x, y)
        DataInputStream(open("geometry.bin")).use { stream ->
            var cursor = 0L
            for (part in matches) {
                while (cursor < part.offset) {
                    val skipped = stream.skip(part.offset - cursor)
                    check(skipped > 0)
                    cursor += skipped
                }
                val bytes = ByteArray(part.size)
                stream.readFully(bytes)
                cursor += part.size
                GZIPInputStream(bytes.inputStream()).bufferedReader().use { reader ->
                    if (part.type == "L") {
                        reader.forEachLine { line ->
                            val (type, name, points) = line.split('\t')
                            if (type == "R") roads.add(name, projection.measure(points).distance)
                            else if (accuracy.venue) venues.add(name, projection.measure(points).distance)
                        }
                    } else {
                        val boundary = projection.measure(reader.readLine())
                        if (boundary.inside && boundary.distance > accuracy.meters + 18) {
                            areas.getOrPut(part.type) { mutableSetOf() }.add(part.name)
                        }
                    }
                }
            }
        }
        val city = areas["5"]?.singleOrNull() ?: return null
        val district = areas["6"]?.singleOrNull().orEmpty()
        val township = areas["8"]?.singleOrNull().orEmpty()
        return PlaceAddress(city, district, township, roads.closest(85.0, 12.0),
            venues.closest(40.0, max(12.0, accuracy.meters * 0.6)))
    }

    // Project WGS84 coordinates (in 1e-5 degrees) around the fix in metres.
    private class Projection(private val x: Int, private val y: Int) {
        private val scale = cos(Math.toRadians(y / 100000.0)) * 1.1132
        data class Hit(val inside: Boolean, val distance: Double)

        fun measure(geometry: String): Hit {
            var inside = false
            var nearest = Double.POSITIVE_INFINITY
            for (line in geometry.split(';')) {
                val points = line.split(',')
                var ax = (points[0].toInt() - x) * scale
                var ay = (points[1].toInt() - y) * 1.1132
                if (points.size == 2) nearest = min(nearest, ax * ax + ay * ay)
                for (i in 2 until points.size step 2) {
                    val bx = (points[i].toInt() - x) * scale
                    val by = (points[i + 1].toInt() - y) * 1.1132
                    val dx = bx - ax
                    val dy = by - ay
                    if ((ay > 0) != (by > 0) && ax - ay * dx / dy > 0) inside = !inside
                    val length = dx * dx + dy * dy
                    val t = if (length == 0.0) 0.0 else (-(ax * dx + ay * dy) / length).coerceIn(0.0, 1.0)
                    val px = ax + t * dx
                    val py = ay + t * dy
                    nearest = min(nearest, px * px + py * py)
                    ax = bx
                    ay = by
                }
            }
            return Hit(inside, sqrt(nearest))
        }
    }
}
