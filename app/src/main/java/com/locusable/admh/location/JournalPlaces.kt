package com.locusable.admh.location

import android.content.Context
import com.locusable.admh.data.session.SessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class RecordedCity(val blockId: String, val at: Long, val city: City)

internal object JournalPlaces {
    private const val SOURCES = """FROM ambient_memory m JOIN block_source s ON s.memory_id=m.record_key"""

    suspend fun forEntry(context: Context, blockId: String): List<RecordingPlace> = withContext(Dispatchers.IO) {
        val history = PlaceHistory.get(context)
        if (history.days().isEmpty()) return@withContext emptyList()
        val sources = SessionStore.read(context) { db ->
            db.rawQuery("SELECT m.session_id,m.started_at $SOURCES WHERE s.block_id=? ORDER BY m.started_at",
                arrayOf(blockId)).use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getLong(1)) }
            }
        }
        val days = mutableMapOf<Long, List<RecordingPlace>>()
        fun on(day: Long) = days.getOrPut(day) { history.read(day) }
        sources.mapNotNull { (session, at) ->
            val day = at / PLACE_DAY
            on(day).atSource(session, at) ?: if (at % PLACE_DAY < PLACE_LIFETIME)
                on(day - 1).atSource(session, at) else null
        }.distinctBy { it.address ?: it.city ?: it.point }
    }

    suspend fun search(context: Context, range: Pair<Long, Long>, city: String, limit: Int, place: String = ""): List<RecordedCity> =
        withContext(Dispatchers.IO) {
            val history = PlaceHistory.get(context)
            val catalog = CityCatalog.get(context)
            fun RecordingPlace.accepted() = this.city?.matches(city) == true && matches(place)
            val hits = linkedMapOf<Pair<String, CityKey>, RecordedCity>()
            for (day in history.days()) {
                val start = maxOf(range.first, day * PLACE_DAY)
                val until = minOf(range.second, (day + 1) * PLACE_DAY + PLACE_LIFETIME)
                if (start >= until) continue
                val places = history.read(day).map { it.withAddress(it.address, catalog) }
                if (places.none { it.accepted() }) continue
                SessionStore.read(context) { db ->
                    db.rawQuery("""SELECT s.block_id,m.session_id,m.started_at $SOURCES
                        WHERE m.started_at>=? AND m.started_at<? ORDER BY m.started_at DESC,s.block_id""",
                        arrayOf(start.toString(), until.toString())).use { cursor ->
                        while (cursor.moveToNext()) {
                            val at = cursor.getLong(2)
                            val source = places.atSource(cursor.getString(1), at) ?: continue
                            if (!source.accepted()) continue
                            val near = source.city ?: continue
                            val id = cursor.getString(0)
                            hits.putIfAbsent(id to catalog.identity(near), RecordedCity(id, at, near))
                            if (hits.size >= limit) break
                        }
                    }
                }
                if (hits.size >= limit) break
            }
            hits.values.sortedByDescending { it.at }
        }
}
