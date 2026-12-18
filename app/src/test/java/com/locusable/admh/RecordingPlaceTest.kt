package com.locusable.admh

import com.locusable.admh.application.memory.*
import com.locusable.admh.location.*
import java.io.File
import java.time.ZonedDateTime
import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecordingPlaceTest {
    @Test fun recordingPlaceFiltersMustComeFromTheCurrentRequest() {
        checkRecordingPlaceRequest("查在深圳南山区录的日记", "深圳市", "南山区")
        checkRecordingPlaceRequest("Where did I record this in Paris?", "paris", "")
        checkRecordingPlaceRequest("我在深圳时讨论了什么？", "深圳", "")
        checkRecordingPlaceRequest("昨天录音时我在哪儿？", "", "")
        for ((request, city, place) in listOf(
            Triple("帮我查昨天的日记", "", ""),
            Triple("我昨天的钥匙在哪儿", "", ""),
            Triple("Where did I leave the keys?", "", ""),
            Triple("Find recordings in Newark", "", "New"),
            Triple("昨天开会提到深圳了吗", "深圳", ""),
            Triple("昨天录音在哪里", "深圳", ""),
            Triple("昨天在深圳录了什么", "深圳", "南山区"),
            Triple("周一在南山区录了什么", "广州", "南山区"),
        )) assertThrows(IllegalArgumentException::class.java) { checkRecordingPlaceRequest(request, city, place) }
    }

    private val fix = PositionFix(22.54634, 114.06561, 2000f, 30 * MINUTE)
    private val city = City(CoarsePoint(2255,11407), "Shenzhen", "深圳")
    private val catalog by lazy { File("src/main/assets/nearby-cities.tsv").useLines { CityCatalog(it) } }
    private val span = RecordingPlace("session-a", PLACE_DAY - MINUTE, PLACE_DAY + MINUTE, fix.coarse(), city)

    @Test fun validPassiveFixNeverStartsAnActiveRequest() = runBlocking {
        val budget = LocationBudget()
        val older = fix.copy(elapsed = fix.elapsed - 30_000)
        repeat(60) { i ->
            val at = fix.elapsed + i * MINUTE
            if (budget.check(at)) {
                val current = fix.copy(elapsed = at)
                assertEquals(current, budget.resolve(at, listOf(older, current)) { error("active request") })
            }
        }
    }

    @Test fun continuousSpeechWithNoFixCapsActiveRequestsAndSurvivesProviderErrors() = runBlocking {
        val budget = LocationBudget()
        var checks = 0
        var requests = 0
        repeat(3600) { second ->
            val at = second * 1000L
            if (budget.check(at)) {
                checks++
                runCatching { budget.resolve(at, emptyList()) {
                    requests++
                    if (requests == 1) throw SecurityException()
                    null
                } }
            }
        }
        assertEquals(30, checks)
        assertEquals(6, requests)
        budget.resume()
        assertTrue(budget.check(3599999))
        assertNull(budget.resolve(3599999, emptyList()) { error("reset bypassed rate limit") })
    }

    @Test fun staleFutureAndImpreciseFixesAreIgnoredBeforeLoadingCities() {
        val now = fix.elapsed
        for (invalid in listOf(fix.copy(elapsed = now + 1), fix.copy(elapsed = now - 3 * MINUTE - 1),
            fix.copy(latitude = Double.NaN), fix.copy(longitude = 181.0),
            fix.copy(accuracy = 0f), fix.copy(accuracy = 5001f))) {
            assertNull(invalid.forSpeech("a", 5000, 5500, now) { error("unnecessary lookup") })
        }
        assertNull(fix.forSpeech("a", 5000, 95000, now) { error("clock moved") })
        val place = checkNotNull(fix.forSpeech("a", 5000, 5500, now + MINUTE) { listOf(city) })
        assertEquals(5500 + 9 * MINUTE, place.end)
        assertEquals(5000L, place.start)
        assertEquals(city.center, place.point)
    }

    @Test fun locationUsesRecordingSessionAndSourceTimeAcrossMidnight() {
        val places = listOf(span)
        assertNull(places.atSource("session-b", PLACE_DAY))
        assertNull(places.atSource(span.session, span.start - 1))
        assertEquals(span, places.atSource(span.session, span.start))
        assertEquals(span, places.atSource(span.session, PLACE_DAY))
        assertNull(places.atSource(span.session, span.end))
        assertNull(places.atSource(span.session, PLACE_DAY * 2))
    }

    @Test fun offlineNamesAreApproximateAndDoNotInventRemoteTowns() {
        val cities = File("src/main/assets/nearby-cities.tsv").readLines().map(City::parse)
        assertTrue(cities.all { it.center.lat in -9000..9000 && it.center.lon in -18000..18000 && it.name.isNotBlank() })
        assertEquals(city, fix.coarse().nearest(cities))
        assertTrue(city.matches("深圳市"))
        assertTrue(city.matches("shenzhen"))
        assertFalse(city.matches("广州"))
        assertEquals("杭州", CoarsePoint(3027,12015).nearest(cities)?.label(true))
        assertNull(CoarsePoint(0,0).nearest(cities))
    }

    @Test fun locationHistoryIsEncryptedAndCannotBeSwappedBetweenDays() {
        val cipher = PlaceCipher(KeyGenerator.getInstance("AES").generateKey())
        val places = listOf(span, span.copy(city = null))
        val data = cipher.encrypt(0, places)
        assertFalse(data.contentEquals(cipher.encrypt(0, places)))
        assertFalse(String(data).contains(span.session))
        assertFalse(String(data).contains(city.name))
        assertEquals(places, cipher.decrypt(0, data))
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(1, data) }
        data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { cipher.decrypt(0, data) }
    }

    @Test fun chatOnlySeesCityLabelsForScopedQueries() {
        val time = ConversationTime(ZonedDateTime.parse("2026-12-18T17:00:00+08:00"))
        assertThrows(IllegalArgumentException::class.java) { recordingPlaceRange(time, JSONObject()) }
        assertThrows(IllegalArgumentException::class.java) { recordingPlaceRange(time, JSONObject().put("time_scope", "all")) }
        assertEquals(0L, recordingPlaceRange(time, JSONObject().put("city", "深圳")).first)
        val today = recordingPlaceRange(time, JSONObject().put("time_scope", "today"))
        assertTrue(today.first > 0)
        assertEquals(today, recordingPlaceRange(time, JSONObject().put("offset", 10)))
        val response = RecordedCity("entry", span.start, city).forChat(true, time, catalog)
        assertEquals(setOf("block_id","source_time","recorded_near"), response.keys().asSequence().toSet())
        assertEquals(city.zh, response.getString("recorded_near"))
    }

    @Test fun districtCountyAndArbitraryProviderLabelsNeverLeaveTheDevice() {
        val time = ConversationTime(ZonedDateTime.parse("2026-12-18T17:00:00+08:00"))
        val local = catalog.cities.filter { it.zh in setOf("噶尔县", "八德区", "玛沁县", "共和县", "桃園區") }
        assertEquals(5, local.size)
        val provider = systemAddress(PlaceAccuracy(15f, 0, 0f, true), 5.0, "南山区", null, null,
            null, null, null, null)
        val district = checkNotNull(span.withAddress(provider, catalog).city)
        for (unverified in local + listOf(district, city.copy(zh = "某街道"), city.copy(name = "Private address"))) {
            for (zh in listOf(true, false)) {
                val result = RecordedCity("entry", span.start, unverified).forChat(zh, time, catalog)
                assertEquals(setOf("block_id", "source_time"), result.keys().asSequence().toSet())
            }
        }
        assertEquals("Shenzhen", catalog.chatLabel(city, false))
    }
}
