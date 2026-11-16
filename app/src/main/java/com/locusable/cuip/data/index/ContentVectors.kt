package com.locusable.cuip.data.index

import androidx.work.*
import com.locusable.cuip.domain.card.CardRecord
import com.locusable.cuip.symbols.*
import java.io.*
import java.security.MessageDigest
import kotlinx.coroutines.*

internal object ContentVectors {
    const val DIMENSIONS = 384
    const val VERSION = "content-v3:${EmbeddingModelStore.VERSION}"

    fun source(record: CardRecord): String = buildString {
        append(record.text.trim())
        if (record.title.isNotBlank()) append("\n").append(record.title)
        if (record.tags.isNotEmpty()) append("\n").append(record.tags.joinToString(" "))
        if (record.reminderText.isNotBlank()) append("\n").append(record.reminderText.trim())
        record.reminderAt?.let { append("\n").append(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.of(record.zoneId))) }
        record.measurementEntry?.let { append("\n").append(it.metric).append("：").append(it.quantity) }
        record.ledgerEntry?.let {
            append("\n").append(it.typeLabel).append("：").append(it.amountLabel)
            if (it.people.isNotEmpty()) append("\n").append(it.people.joinToString("、"))
            if (it.items.isNotEmpty()) append("\n").append(it.items.joinToString("、"))
        }
        record.items.forEach { append("\n").append(it.name.trim()).append("：").append(it.location.trim()) }
    }

    fun fingerprint(record: CardRecord): String = MessageDigest.getInstance("SHA-256")
        .digest((VERSION + "\n" + source(record)).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun serialize(record: CardRecord, vector: FloatArray): ByteArray {
        require(vector.size == DIMENSIONS && vector.all { it.isFinite() } && vector.any { it != 0f })
        return ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeUTF(fingerprint(record))
                vector.forEach(out::writeFloat)
            }
        }.toByteArray()
    }

    fun read(record: CardRecord): FloatArray? = read(File(record.audio.parentFile, "${record.id}.vector"), fingerprint(record))

    fun read(file: File, fingerprint: String): FloatArray? = runCatching {
        val bytes = android.util.AtomicFile(file).readFully()
        if (bytes.size != 66 + DIMENSIONS * 4) return null
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readUTF() != fingerprint) return null
            FloatArray(DIMENSIONS) { input.readFloat() }.takeIf { values ->
                values.all { it.isFinite() } && values.any { it != 0f }
            }
        }
    }.getOrNull()
}
