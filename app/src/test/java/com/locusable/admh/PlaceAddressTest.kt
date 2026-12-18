package com.locusable.admh

import com.locusable.admh.application.memory.*
import com.locusable.admh.location.*
import java.io.File
import java.time.ZonedDateTime
import javax.crypto.KeyGenerator
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaceAddressTest {
    private val map = OfflinePlaces { File("src/main/assets/nearby-places", it).inputStream() }
    private val precise = PlaceAccuracy(12f, 2000, 0f, true)
    private val fix = PositionFix(22.52596, 113.93108, precise.meters, 5000L)
    private val city = City(CoarsePoint(2255,11407), "Shenzhen", "深圳")
    private val sample = RecordingPlace("test", 1000, 601000, fix.coarse(), city)
    private val catalog by lazy { File("src/main/assets/nearby-cities.tsv").useLines { CityCatalog(it) } }

    @Test fun preferAnAccurateRecentCachedFixWithoutRequestingAnother() = runBlocking {
        val recent = fix.copy(accuracy = 1800f, elapsed = 10000L)
        assertEquals(fix, LocationBudget().resolve(10000L, listOf(fix, recent)) { error("unexpected request") })
        val later = recent.copy(elapsed = 50000L)
        assertEquals(later, LocationBudget().resolve(50000L, listOf(fix, later)) { error("unexpected request") })
    }

    @Test fun newPlacesInOneRoundedAreaReplaceOnlyTheOverlappingTime() {
        val first = sample.copy(address = PlaceAddress("深圳市", "南山区", "粤海街道", "海天二路", "甲大厦"))
        val second = first.copy(start = 91000, address = first.address?.copy(venue = "乙大厦"))
        val places = mutableListOf(first)
        places.appendPlace(second)
        assertEquals(2, places.size)
        assertEquals(second.start, places.first().end)
        assertEquals("甲大厦", places.atSource("test", 90999)?.address?.venue)
        assertEquals("乙大厦", places.atSource("test", 91000)?.address?.venue)
    }

    @Test fun shenzhenSamplesResolveOfflineUsingUnroundedCoordinates() {
        val near = checkNotNull(map.resolve(fix, precise))
        val mall = checkNotNull(map.resolve(fix.copy(latitude = 22.51923, longitude = 113.94051), precise))
        val central = checkNotNull(map.resolve(fix.copy(latitude = 22.54634, longitude = 114.06561), precise))
        assertEquals("深圳市", near.city)
        assertEquals("南山区", near.district)
        assertEquals("粤海街道", near.township)
        assertEquals("腾讯滨海大厦", near.venue)
        assertEquals("深圳市南山区 · 粤海街道 · 海天二路 · 腾讯滨海大厦", near.label())
        assertEquals("深圳湾万象城", mall.venue)
        assertEquals("科苑南路", mall.road)
        assertEquals("福田区", central.district)
        assertFalse(central.matches("南山区"))
        assertNull(map.resolve(fix.copy(latitude = 0.0, longitude = 0.0), precise))
    }

    @Test fun lowConfidenceNeverClaimsAVenueOrStreet() {
        val boundary = checkNotNull(map.resolve(fix.copy(latitude = 22.52203, longitude = 113.98671), precise))
        assertEquals("深圳市", boundary.city)
        assertTrue(boundary.district.isEmpty())
        val coarse = checkNotNull(map.resolve(fix, precise.copy(meters = 900f, precise = false)))
        assertEquals("", coarse.venue)
        assertEquals("", coarse.township)
        assertEquals("", coarse.road)
        assertEquals("", map.resolve(fix, precise.copy(speed = 9f))?.venue)
        assertEquals("", map.resolve(fix, precise.copy(age = 50_000))?.venue)
        assertEquals("", map.resolve(fix, precise.copy(meters = 75f))?.venue)
        val shops = NearbyNames()
        shops.add("A", 8.0)
        shops.add("A", 12.0)
        assertEquals("A", shops.closest(40.0, 12.0))
        shops.add("B", 11.0)
        assertEquals("", shops.closest(40.0, 12.0))
    }

    @Test fun localPlaceFilteringAndEncryptedHistoryKeepOldRowsReadable() {
        val address = checkNotNull(map.resolve(fix, precise))
        val place = sample.withAddress(address, catalog)
        val cipher = PlaceCipher(KeyGenerator.getInstance("AES").generateKey())
        val rows = listOf(sample, sample.copy(city = null), place, place.copy(city = null))
        val bytes = cipher.encrypt(0, rows)
        assertFalse(String(bytes).contains("腾讯"))
        assertEquals(rows, cipher.decrypt(0, bytes))
        for (query in listOf("深圳", "Shenzhen", "深圳市南山区", "南山", "粤海街道", "腾讯滨海大厦")) {
            assertTrue(query, place.matches(query))
        }
        val later = checkNotNull(listOf(place).atSource("test", 121000))
        assertFalse(later.matches("腾讯滨海大厦"))
        assertTrue(later.matches("南山区"))
        val time = ConversationTime(ZonedDateTime.parse("2026-12-18T17:00:00+08:00"))
        assertEquals(0L, recordingPlaceRange(time, JSONObject().put("place", "粤海街道")).first)
        val output = RecordedCity("id", place.start, checkNotNull(place.city)).forChat(true, time, catalog).toString()
        assertFalse(output.contains("南山"))
        assertFalse(output.contains("腾讯"))
        assertFalse(output.contains("113.93"))
    }

    @Test fun districtAndVenueCanBeCombinedWithoutErasingCharactersInNames() {
        val near = checkNotNull(map.resolve(fix, precise))
        for (query in listOf("深圳市南山区", "深圳南山区腾讯滨海大厦", "南山区腾讯滨海大厦", "粤海街道 · 腾讯滨海大厦")) {
            assertTrue(query, near.matches(query))
        }
        assertFalse(near.matches("福田区腾讯滨海大厦"))
        val market = checkNotNull(map.resolve(fix.copy(latitude = 22.73804, longitude = 113.77744), precise))
        assertEquals("沙井海鲜批发市场", market.venue)
        assertTrue(market.matches("市场"))
        assertTrue(market.matches("深圳 市场"))
        assertTrue(market.matches("深圳市市场"))
        assertFalse(market.matches("批发场"))
        val shop = market.copy(venue = "生活超市")
        assertTrue(shop.matches("超市"))
        assertTrue(shop.matches("宝安区生活超市"))
        assertFalse(shop.matches("市场"))
        val square = market.copy(venue = "沙井市民广场")
        assertFalse(square.matches("深圳 市场"))
        assertFalse(square.matches("深圳市场"))
        assertTrue(square.matches("深圳 市民广场"))
        assertFalse(square.copy(venue = "人民广场").matches("深圳 市民广场"))
    }

    @Test fun distantShenzhenNeighborhoodsUseTheSameBilingualCityForOldAndNewSamples() {
        for (lon in listOf(114.48, 114.50)) {
            val position = fix.copy(latitude = 22.590, longitude = lon)
            val point = position.coarse()
            val local = checkNotNull(map.resolve(position, precise))
            assertEquals("深圳市", local.city)
            assertNotEquals(city, point.nearest(catalog.cities))
            val raw = sample.copy(point = point, city = null)
            val legacy = raw.copy(city = City(point, "深圳市", "深圳市"), address = local)
            for (place in listOf(raw, legacy)) {
                val resolved = place.withAddress(local, catalog)
                assertEquals(city, resolved.city)
                assertTrue(resolved.matches("Shenzhen"))
                assertTrue(resolved.matches("深圳市"))
            }
        }
    }

    @Test fun sharedEnglishNamesDoNotMergeDistinctCitiesAndUnlistedNamesIgnoreTheFix() {
        for (name in listOf("Suzhou", "Fuzhou", "Taizhou")) {
            val cities = catalog.cities.filter { it.name == name }
            assertEquals(2, cities.map(catalog::identity).distinct().size)
        }
        val unlisted = City(CoarsePoint(2259, 11448), "未知城", "未知城")
        assertEquals(catalog.identity(unlisted), catalog.identity(unlisted.copy(center = CoarsePoint(2259, 11450))))
    }

    @Test fun onlineLookupRequiresExplicitOptInAndIncompleteOfflineData() = runBlocking {
        val cityOnly = PlaceAddress("深圳市")
        val full = PlaceAddress("深圳市", "南山区", "粤海街道", "海天二路", "腾讯滨海大厦")
        var calls = 0
        suspend fun query(enabled: Boolean, local: PlaceAddress?, quality: PlaceAccuracy = precise) =
            resolveAddress(quality, { local }, { enabled }) { calls++; full }
        assertNull(query(false, null))
        assertEquals(cityOnly, query(false, cityOnly))
        assertEquals(full, query(true, full))
        assertNull(query(true, null, precise.copy(precise = false)))
        assertEquals(0, calls)
        assertEquals(full, query(true, cityOnly))
        assertEquals(1, calls)
        assertEquals(cityOnly, resolveAddress(precise, { cityOnly }, { true }) { throw java.io.IOException() })
        var allowed = true
        assertEquals(cityOnly, resolveAddress(precise, { cityOnly }, { allowed }) { allowed = false; full })
        assertEquals(cityOnly, cityOnly.supplement(full.copy(city = "广州市")))
    }

    @Test fun providerStreetNumbersAndFarawayPremisesAreNotVenueNames() {
        fun fromSystem(distance: Double, name: String) = systemAddress(precise, distance, "深圳市", "广东省",
            "南山区", "粤海街道", "海天二路", null, name)
        assertEquals("腾讯滨海大厦", fromSystem(12.0, "腾讯滨海大厦")?.venue)
        assertEquals("", fromSystem(12.0, "海天二路33号")?.venue)
        assertEquals("", fromSystem(12.0, "33")?.venue)
        assertEquals("", fromSystem(80.0, "腾讯滨海大厦")?.venue)
        assertNull(fromSystem(2000.0, "腾讯滨海大厦"))
    }
}
