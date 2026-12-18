package com.locusable.admh.data

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.ByteBuffer
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val MAX_IMAGE_BYTES = 6 * 1024 * 1024

internal suspend fun loadJournalImage(uri: URI): Bitmap = withContext(Dispatchers.IO) {
    val connection = uri.toURL().openConnection() as HttpsURLConnection
    val bytes = try {
        connection.instanceFollowRedirects = false
        connection.useCaches = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        require(connection.responseCode == 200 && connection.contentLengthLong <= MAX_IMAGE_BYTES)
        connection.inputStream.use { stream ->
            val result = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                require(result.size() + count <= MAX_IMAGE_BYTES)
                result.write(buffer, 0, count)
            }
            result.toByteArray()
        }
    } finally {
        connection.disconnect()
    }
    ensureActive()
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        val longest = maxOf(info.size.width, info.size.height)
        if (longest > 2048) decoder.setTargetSampleSize(1 + (longest - 1) / 2048)
    }
}
