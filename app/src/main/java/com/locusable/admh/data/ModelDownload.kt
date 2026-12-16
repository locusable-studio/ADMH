package com.locusable.admh.data

import android.util.Log
import com.locusable.admh.R
import com.locusable.admh.appText
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

internal object ModelDownload {
    private class Failure(val text: String, detail: String, cause: Exception? = null) : Exception(detail, cause)

    fun requireDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw Failure(appText(R.string.model_directory_error), "Cannot create ${directory.name} directory")
        }
    }

    fun requireSpace(directory: File, bytes: Long, message: Int) {
        if (directory.usableSpace <= bytes) {
            throw Failure(appText(message), "Insufficient space in ${directory.name} directory")
        }
    }

    suspend fun matches(file: File, sha256: String): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                coroutineContext.ensureActive()
                val count = stream.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == sha256
    }

    suspend fun file(
        url: String,
        target: File,
        size: Long,
        sha256: String,
        readTimeout: Int,
        onVerifying: () -> Unit = {},
        onProgress: (Long) -> Unit,
    ) {
        val partial = File(target.parentFile, "${target.name}.part")
        val connection = network(target.name) { (URL(url).openConnection() as HttpURLConnection) }.apply {
            connectTimeout = 30_000
            this.readTimeout = readTimeout
            setRequestProperty("Accept-Encoding", "identity")
        }
        try {
            val status = network(target.name) { connection.responseCode }
            if (status != HttpURLConnection.HTTP_OK) {
                throw Failure(appText(R.string.model_download_http_error, status), "${target.name}: HTTP $status")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var received = 0L
            var reported = 0L
            network(target.name) {
                connection.inputStream.use { input ->
                    storage(target.name) {
                        partial.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                coroutineContext.ensureActive()
                                val count = network(target.name) { input.read(buffer) }
                                if (count < 0) break
                                received += count
                                if (received > size) {
                                    throw Failure(appText(R.string.model_size_error), "${target.name}: exceeds $size bytes")
                                }
                                output.write(buffer, 0, count)
                                digest.update(buffer, 0, count)
                                if (received - reported >= 256 * 1024) {
                                    onProgress(received)
                                    reported = received
                                }
                            }
                        }
                    }
                }
            }
            onVerifying()
            if (received != size) {
                throw Failure(appText(R.string.download_incomplete), "${target.name}: received $received of $size bytes")
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != sha256) {
                throw Failure(appText(R.string.model_checksum_error), "${target.name}: SHA-256 mismatch")
            }
            coroutineContext.ensureActive()
            if (!partial.renameTo(target)) {
                throw Failure(appText(R.string.model_download_save_error), "Cannot install ${target.name}")
            }
        } finally {
            connection.disconnect()
            partial.delete()
        }
    }

    fun writeVersion(marker: File, version: String) = storage(marker.name) { marker.writeText(version) }

    fun message(model: String, error: Exception): String {
        Log.w("ModelDownload", "$model download failed", error)
        return (error as? Failure)?.text ?: appText(R.string.model_download_error)
    }

    private inline fun <T> network(file: String, block: () -> T): T = try {
        block()
    } catch (error: SocketTimeoutException) {
        throw Failure(appText(R.string.model_download_timeout), "$file: network timeout", error)
    } catch (error: EOFException) {
        throw Failure(appText(R.string.download_incomplete), "$file: connection ended early", error)
    } catch (error: IOException) {
        throw Failure(appText(R.string.download_network_error), "$file: network I/O failed", error)
    }

    private inline fun <T> storage(file: String, block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        throw Failure(appText(R.string.model_download_save_error), "$file: local write failed", error)
    } catch (error: SecurityException) {
        throw Failure(appText(R.string.model_download_save_error), "$file: local write denied", error)
    }
}
