package com.locusable.admh.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

private const val REPOSITORY = "locusable-studio/ADMH"
private const val OFFICIAL_CERTIFICATE = "78bf51fe89dd58aec4872544f6affd456dcc2532909be9c2e9f227261b31efb3"
private val LATEST = URI("https://api.github.com/repos/$REPOSITORY/releases/latest")
private val VERSION_TAG = Regex("v[0-9]+\\.[0-9]+\\.[0-9]+(?:\\.[0-9]+)?")
private val SHA256 = Regex("[0-9a-f]{64}")
private val RELEASE_HOSTS = setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")
private const val MAX_RELEASE_BYTES = 512 * 1024L
private const val MAX_MANIFEST_BYTES = 8192L
private const val MAX_APK_BYTES = 128 * 1024 * 1024L
private const val CACHE_RETENTION_MS = 24 * 60 * 60 * 1000L
internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"

class UpdateFileProvider : FileProvider()

internal data class ReleaseUpdate(
    val versionCode: Long,
    val versionName: String,
    val notes: String,
    val apkUrl: URI,
    val apkBytes: Long,
    val sha256: String,
) {
    fun toJson(): String = JSONObject().put("versionCode", versionCode).put("versionName", versionName)
        .put("notes", notes).put("apkBytes", apkBytes).put("sha256", sha256).toString()

    companion object {
        fun restore(json: String): ReleaseUpdate {
            val stored = JSONObject(json)
            val version = stored.getString("versionName")
            val code = stored.getLong("versionCode")
            val bytes = stored.getLong("apkBytes")
            val digest = stored.getString("sha256")
            check(VERSION_TAG.matches("v$version") && code in 1..2_100_000_000L && bytes in 1..MAX_APK_BYTES && SHA256.matches(digest))
            return ReleaseUpdate(code, version, stored.getString("notes"), URI(apkDownloadUrl(version)), bytes, digest)
        }
    }
}

internal class UpdateRequest {
    @Volatile private var cancelled = false
    private var active: HttpURLConnection? = null

    fun checkActive() {
        if (cancelled || Thread.currentThread().isInterrupted) throw InterruptedIOException("Update cancelled")
    }

    @Synchronized
    fun attach(connection: HttpURLConnection) {
        checkActive()
        active = connection
    }

    @Synchronized
    fun detach(connection: HttpURLConnection): Boolean {
        if (active !== connection) return false
        active = null
        return true
    }

    @Synchronized
    fun cancel(): HttpURLConnection? {
        cancelled = true
        return active.also { active = null }
    }
}

internal class ReleaseUpdateClient(
    private val context: Context,
    private val officialCertificate: String = OFFICIAL_CERTIFICATE,
    private val connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) {
    private val packages = context.packageManager
    private val directory = File(context.cacheDir, "app-updates")

    @Suppress("DEPRECATION")
    fun installedCode(): Long = packages.getPackageInfo(context.packageName, 0).longVersionCode

    @Suppress("DEPRECATION")
    fun supportsOfficialUpdates(): Boolean {
        val installed = packages.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = installed.signingInfo?.apkContentsSigners.orEmpty()
        return signers.size == 1 && MessageDigest.getInstance("SHA-256").digest(signers.single().toByteArray()).toHexString() == officialCertificate
    }

    fun latest(request: UpdateRequest = UpdateRequest()): ReleaseUpdate? {
        val release = try {
            readJson(LATEST, MAX_RELEASE_BYTES, request)
        } catch (error: UpdateHttpException) {
            if (error.status == HttpURLConnection.HTTP_NOT_FOUND) return null
            throw error
        }
        val tag = release.getString("tag_name")
        check(VERSION_TAG.matches(tag) && !release.getBoolean("draft") && !release.getBoolean("prerelease"))
        val version = tag.removePrefix("v")
        val assets = release.getJSONArray("assets")
        val uploaded = (0 until assets.length()).map(assets::getJSONObject).filter { it.optString("state") == "uploaded" }
        val manifest = uploaded.firstOrNull { it.optString("name") == "update.json" } ?: return null
        val manifestUrl = "https://github.com/$REPOSITORY/releases/download/$tag/update.json"
        val apkUrl = apkDownloadUrl(version)
        val apk = uploaded.first { it.optString("name") == "ADMH-$version.apk" }
        val apkBytes = apk.getLong("size")
        check(apkBytes in 1..MAX_APK_BYTES && apk.getString("browser_download_url") == apkUrl)
        check(manifest.getLong("size") in 1..MAX_MANIFEST_BYTES && manifest.getString("browser_download_url") == manifestUrl)
        val metadata = readJson(URI(manifestUrl), MAX_MANIFEST_BYTES, request)
        val code = (metadata.opt("versionCode") as? Int)?.toLong() ?: error("Invalid update versionCode")
        val digest = metadata.getString("sha256")
        check(code in 1..2_100_000_000L && metadata.getString("versionName") == version && SHA256.matches(digest))
        check(metadata.getString("apkUrl") == apkUrl)
        return ReleaseUpdate(code, version, release.optString("body", "").take(4000), URI(apkUrl), apkBytes, digest)
    }

    fun pruneCache(clear: Boolean = false) {
        val expiredBefore = System.currentTimeMillis() - CACHE_RETENTION_MS
        directory.listFiles()?.forEach { if (clear || it.lastModified() < expiredBefore) it.delete() }
    }

    fun hasCachedApk(release: ReleaseUpdate): Boolean = cacheCandidate(release) != null

    private fun cacheCandidate(release: ReleaseUpdate): File? = installFile("${release.sha256}.apk")
        ?.takeIf { it.length() == release.apkBytes && it.lastModified() >= System.currentTimeMillis() - CACHE_RETENTION_MS }

    fun cachedApk(release: ReleaseUpdate, request: UpdateRequest): File? {
        val apk = cacheCandidate(release) ?: return null
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
            val bytes = apk.inputStream().use { input ->
                input.readBounded(release.apkBytes, request) { buffer, length, _ -> digest.update(buffer, 0, length) }
            }
            check(bytes == release.apkBytes && digest.digest().toHexString() == release.sha256)
            verifyArchive(apk, release)
            request.checkActive()
            apk
        } catch (_: Exception) {
            request.checkActive()
            apk.delete()
            null
        }
    }

    fun download(release: ReleaseUpdate, request: UpdateRequest = UpdateRequest(), onProgress: (Int) -> Unit): File {
        check(release.versionCode > installedCode())
        check(directory.mkdirs() || directory.isDirectory)
        val staged = File.createTempFile("download-", ".apk", directory)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var reportedPercent = 0
            val bytes = request(release.apkUrl, request) { input ->
                staged.outputStream().use { output ->
                    input.readBounded(release.apkBytes, request) { buffer, length, total ->
                        digest.update(buffer, 0, length)
                        output.write(buffer, 0, length)
                        val percent = (total * 10 / release.apkBytes).toInt() * 10
                        if (percent > reportedPercent && percent < 100) {
                            reportedPercent = percent
                            onProgress(percent)
                        }
                    }
                }
            }
            check(bytes == release.apkBytes)
            onProgress(100)
            check(digest.digest().toHexString() == release.sha256)
            verifyArchive(staged, release)
            request.checkActive()
            val apk = File(directory, "${release.sha256}.apk")
            check(staged.renameTo(apk))
            return apk
        } finally {
            staged.delete()
        }
    }

    fun installFile(name: String): File? {
        if (!name.endsWith(".apk") || !SHA256.matches(name.removeSuffix(".apk"))) return null
        val base = directory.canonicalFile
        return File(base, name).canonicalFile.takeIf { it.parentFile == base && it.name == name && it.isFile }
    }

    @Suppress("DEPRECATION")
    private fun verifyArchive(file: File, release: ReleaseUpdate) {
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val installed = packages.getPackageInfo(context.packageName, flags)
        val archive = requireNotNull(packages.getPackageArchiveInfo(file.path, flags))
        val signers = installed.signers()
        check(archive.packageName == context.packageName && archive.longVersionCode == release.versionCode &&
            archive.versionName == release.versionName && release.versionCode > installed.longVersionCode &&
            signers.isNotEmpty() && archive.signers() == signers)
    }

    private fun readJson(uri: URI, limit: Long, operation: UpdateRequest): JSONObject = request(uri, operation) { input ->
        val output = ByteArrayOutputStream()
        input.readBounded(limit, operation) { buffer, length, _ -> output.write(buffer, 0, length) }
        JSONObject(output.toString(Charsets.UTF_8.name()))
    }

    private fun <T> request(initial: URI, operation: UpdateRequest, read: (InputStream) -> T): T {
        var uri = initial
        repeat(5) {
            operation.checkActive()
            check(uri.scheme == "https" && uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) && uri.host in RELEASE_HOSTS)
            val connection = connect(uri)
            operation.attach(connection)
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "ADMH-Updater")
                if (uri == LATEST) connection.setRequestProperty("Accept", "application/vnd.github+json")
                when (val status = connection.responseCode) {
                    HttpURLConnection.HTTP_OK -> return connection.inputStream.use(read)
                    301, 302, 303, 307, 308 -> uri = uri.resolve(requireNotNull(connection.getHeaderField("Location")))
                    else -> throw UpdateHttpException(status)
                }
            } finally {
                if (operation.detach(connection)) connection.disconnect()
            }
        }
        throw IOException("Too many update redirects")
    }
}

private fun apkDownloadUrl(version: String): String = "https://github.com/$REPOSITORY/releases/download/v$version/ADMH-$version.apk"

private class UpdateHttpException(val status: Int) : IOException("Update request failed: HTTP $status")

private fun PackageInfo.signers(): Set<String> =
    signingInfo?.apkContentsSigners.orEmpty().mapTo(HashSet()) { it.toCharsString() }

private fun InputStream.readBounded(limit: Long, operation: UpdateRequest, write: (ByteArray, Int, Long) -> Unit): Long {
    val buffer = ByteArray(32 * 1024)
    val deadline = SystemClock.elapsedRealtime() + 10 * 60_000L
    var size = 0L
    while (true) {
        operation.checkActive()
        check(SystemClock.elapsedRealtime() < deadline)
        val length = read(buffer)
        if (length == -1) return size
        size += length
        check(size <= limit)
        write(buffer, length, size)
    }
}
