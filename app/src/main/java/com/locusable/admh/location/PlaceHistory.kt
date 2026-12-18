package com.locusable.admh.location

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray

internal const val PLACE_DAY = 86_400_000L

internal class PlaceCipher(private val key: SecretKey) {
    fun encrypt(day: Long, places: List<RecordingPlace>): ByteArray {
        val rows = JSONArray()
        for (p in places) {
            val row = JSONArray().put(p.session).put(p.start).put(p.end).put(p.point.lat).put(p.point.lon)
            p.city?.let { row.put(it.center.lat).put(it.center.lon).put(it.name).put(it.zh) }
            p.address?.let { row.put(9, JSONArray(listOf(it.city, it.district, it.township, it.road, it.venue))) }
            rows.put(row)
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(day.toString().toByteArray())
        return cipher.iv + cipher.doFinal(rows.toString().toByteArray())
    }

    fun decrypt(day: Long, bytes: ByteArray): List<RecordingPlace> {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
        cipher.updateAAD(day.toString().toByteArray())
        val rows = JSONArray(String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8))
        return List(rows.length()) {
            val row = rows.getJSONArray(it)
            val city = if (row.isNull(5)) null else City(CoarsePoint(row.getInt(5), row.getInt(6)),
                row.getString(7), row.getString(8))
            val address = row.optJSONArray(9)?.let {
                PlaceAddress(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4))
            }
            RecordingPlace(row.getString(0), row.getLong(1), row.getLong(2),
                CoarsePoint(row.getInt(3), row.getInt(4)), city, address)
        }
    }
}

// Access only on IO, independently of journal transactions and microphone reads.
internal class PlaceHistory(private val directory: File, private val cipher: () -> PlaceCipher) {
    private val revision = MutableStateFlow(0L)
    val changes = revision.asStateFlow()
    private fun file(day: Long) = AtomicFile(File(directory, day.toString()))

    @Synchronized fun days(): List<Long> = directory.list().orEmpty().mapNotNull { it.toLongOrNull() }.sortedDescending()

    @Synchronized fun read(day: Long): List<RecordingPlace> {
        val file = file(day)
        if (!file.baseFile.exists()) return emptyList()
        return cipher().decrypt(day, file.readFully())
    }

    private fun write(day: Long, places: List<RecordingPlace>) {
        val file = file(day)
        if (places.isEmpty()) {
            file.delete()
        } else {
            val bytes = cipher().encrypt(day, places)
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
        }
        revision.update { it + 1 }
    }

    @Synchronized fun add(place: RecordingPlace) {
        val day = place.start / PLACE_DAY
        val places = read(day).toMutableList()
        places.appendPlace(place)
        write(day, places)
    }

    @Synchronized fun finish(last: RecordingPlace, at: Long) {
        if (at >= last.end) return
        val day = last.start / PLACE_DAY
        val places = read(day)
        val tail = places.lastOrNull() ?: return
        if (tail.session != last.session || tail.end != last.end) return
        write(day, places.dropLast(1) + listOfNotNull(tail.copy(end = at).takeIf { it.start < at }))
    }

    @Synchronized fun clear() {
        directory.listFiles().orEmpty().forEach { check(it.delete()) }
        revision.update { it + 1 }
    }

    companion object {
        private const val ALIAS = "admh-recording-place-v1"
        private val stores = mutableMapOf<File, PlaceHistory>()

        @Synchronized fun get(context: Context): PlaceHistory {
            val directory = File(context.noBackupFilesDir, "recording-places")
            return stores.getOrPut(directory) {
                val cipher by lazy {
                    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    val key = store.getKey(ALIAS, null) as? SecretKey ?:
                        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                            generateKey()
                        }
                    PlaceCipher(key)
                }
                PlaceHistory(directory) { cipher }
            }
        }
    }
}
