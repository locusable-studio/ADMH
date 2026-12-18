package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.locusable.admh.data.RecordingDatabase
import com.locusable.admh.data.memory.EntryDraft
import com.locusable.admh.data.memory.JournalStore
import com.locusable.admh.data.memory.MemoryStore
import com.locusable.admh.domain.memory.MemorySegment
import com.locusable.admh.location.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class JournalRecordingPlaceTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val root = Files.createTempDirectory(app.cacheDir.toPath(), "place-test-").toFile()
    private val context = object : ContextWrapper(app) {
        override fun getFilesDir() = root
        override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
    }

    @After fun cleanup() {
        RecordingDatabase.get(context).close()
        root.deleteRecursively()
    }

    @Test fun mergedAssetsResolveAShenzhenStreetWithoutLocationPermission() {
        val map = OfflinePlaces { app.assets.open("nearby-places/$it") }
        val fix = PositionFix(22.52596, 113.93108, 12f, 5000)
        val place = map.resolve(fix, PlaceAccuracy(12f, 2000, 0f, true))
        assertEquals("深圳市南山区 · 粤海街道 · 海天二路 · 腾讯滨海大厦", place?.label())
    }

    @Test fun anEntryWithTwoOldDapengLocationsMatchesShenzhenOnlyOnce() = runBlocking {
        val history = PlaceHistory.get(context)
        val rows = listOf(11448, 11450).mapIndexed { index, longitude ->
            val point = CoarsePoint(2259, longitude)
            val at = 1000L + index * MINUTE
            history.add(RecordingPlace("a", at, at + MINUTE, point, City(point, "深圳市", "深圳市"),
                PlaceAddress("深圳市", "龙岗区", "大鹏街道")))
            MemorySegment("sample$index", "a", at, at + 500, "讨论行程").also { MemoryStore.save(context, it) }
        }
        JournalStore.commit(context, rows, listOf(EntryDraft("行程", sources = rows.map { it.id }.toSet())))
        for (query in listOf("Shenzhen", "深圳市")) {
            val result = JournalPlaces.search(context, 0L to PLACE_DAY, query, 10, "大鹏街道").single()
            assertEquals(rows.last().startedAt, result.at)
            assertEquals("Shenzhen", result.city.name)
        }
    }

    @Test fun delayedOrganizationUsesOnlyTheMatchingRecordingAndHonorsDisableAndClear() = runBlocking {
        val history = PlaceHistory.get(context)
        val point = CoarsePoint(2255, 11407)
        val city = City(point, "Shenzhen", "深圳")
        val place = RecordingPlace("a", PLACE_DAY - MINUTE, PLACE_DAY + MINUTE, point, city,
            PlaceAddress("深圳市", "南山区", "粤海街道", "海天二路", "腾讯滨海大厦"))
        history.add(place)
        history.finish(place, PLACE_DAY + 5000)
        assertEquals(PLACE_DAY + 5000, history.read(0).single().end)
        val rows = listOf(
            MemorySegment("origin","a",PLACE_DAY,PLACE_DAY+900,"我们明天去广州参加会议"),
            MemorySegment("other","b",PLACE_DAY,PLACE_DAY+500,"下周在深圳讨论合同"),
            MemorySegment("after","a",PLACE_DAY+5000,PLACE_DAY+6000,"准备明天的会议材料"),
        )
        rows.forEach { row ->
            MemoryStore.save(context, row)
            JournalStore.commit(context, listOf(row), listOf(EntryDraft(row.text, sources = setOf(row.id))))
        }
        val db = RecordingDatabase.get(context).readableDatabase
        val blocks = JournalStore.blocks(db)
        assertEquals(3, blocks.size)
        val matched = blocks.single { it.title == rows[0].text }
        assertEquals(city, JournalPlaces.forEntry(context, matched.id).single().city)
        for (block in blocks - matched) assertTrue(JournalPlaces.forEntry(context, block.id).isEmpty())
        val range = PLACE_DAY to PLACE_DAY + 10_000
        assertTrue(JournalPlaces.search(context, range, "广州", 10).isEmpty())
        assertEquals(matched.id, JournalPlaces.search(context, range, "深圳市", 10).single().blockId)
        for (name in listOf("南山区", "粤海街道", "海天二路", "腾讯滨海大厦")) {
            assertEquals(matched.id, JournalPlaces.search(context, range, "深圳", 10, name).single().blockId)
        }
        assertTrue(JournalPlaces.search(context, range, "广州", 10, "南山区").isEmpty())
        history.clear()
        assertTrue(JournalPlaces.forEntry(context, matched.id).isEmpty())
        assertEquals(blocks, JournalStore.blocks(db))
        assertEquals(rows[0].text, MemoryStore.read(db, "origin")?.text)
    }
}
