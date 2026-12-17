package com.locusable.admh

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.locusable.admh.ui.settings.AboutSettingsPage
import com.locusable.admh.ui.settings.AiSetupScreen
import com.locusable.admh.ui.settings.AppUpdateDialog
import com.locusable.admh.ui.settings.AppUpdateHost
import com.locusable.admh.update.AppUpdateCoordinator
import com.locusable.admh.update.ReleaseUpdate
import com.locusable.admh.update.ReleaseUpdateClient
import com.locusable.admh.update.UpdateStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class AppUpdateTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<Context>()
    private val version = "2026.12.8"
    private val origin = "https://github.com/locusable-studio/ADMH/releases/download/v$version/"
    private val apkUrl = URI("${origin}ADMH-$version.apk")
    private val digest = "f".repeat(64)
    private val update = ReleaseUpdate(2000, version, "- A new update", apkUrl, 1, digest)

    @Test fun releaseMetadataMatchesThePublishedAssets() {
        val requests = mutableListOf<String>()
        val client = ReleaseUpdateClient(app) { uri ->
            requests += uri.toString()
            if (requests.size == 1) response(uri, release().toString().toByteArray())
            else response(uri, metadata().toString().toByteArray())
        }
        assertEquals(update, client.latest())
        assertEquals(listOf("https://api.github.com/repos/locusable-studio/ADMH/releases/latest", "${origin}update.json"), requests)
    }

    @Test fun fourPartReleaseTagsAndRestoredUpdatesAreSupported() {
        val fourPart = "$version.1"
        val expected = update.copy(versionName = fourPart,
            apkUrl = URI("https://github.com/locusable-studio/ADMH/releases/download/v$fourPart/ADMH-$fourPart.apk"))
        val client = ReleaseUpdateClient(app) { uri ->
            val body = if (uri.host == "api.github.com") release() else metadata()
            response(uri, body.toString().replace(version, fourPart).toByteArray())
        }
        assertEquals(expected, client.latest())
        assertEquals(expected, ReleaseUpdate.restore(expected.toJson()))
        val invalid = expected.toJson().replace(fourPart, "$fourPart.2")
        assertThrows(IllegalStateException::class.java) { ReleaseUpdate.restore(invalid) }
    }

    @Test fun prereleasesAndMismatchedApkUrlsAreNotOffered() {
        val prerelease = ReleaseUpdateClient(app) { uri -> response(uri, release(prerelease = true).toString().toByteArray()) }
        val mismatched = ReleaseUpdateClient(app) { uri ->
            val body = if (uri.host == "api.github.com") release() else metadata().put("apkUrl", "${origin}other.apk")
            response(uri, body.toString().toByteArray())
        }
        assertThrows(IllegalStateException::class.java) { prerelease.latest() }
        assertThrows(IllegalStateException::class.java) { mismatched.latest() }
    }

    @Test fun unavailableReleaseIsNotAnUpdateAndUnexpectedRedirectIsNotFollowed() {
        assertNull(ReleaseUpdateClient(app) { uri -> response(uri, status = 404) }.latest())
        val hosts = mutableListOf<String>()
        val client = ReleaseUpdateClient(app) { uri ->
            hosts += uri.host
            response(uri, status = 302, location = "https://example.invalid/update.json")
        }
        assertThrows(IllegalStateException::class.java) { client.latest() }
        assertEquals(listOf("api.github.com"), hosts)
    }

    @Test fun rejectsCorruptApkAndDoesNotLeaveAnInstallableFile() = withCache { context, root ->
        val client = ReleaseUpdateClient(context) { uri -> response(uri, byteArrayOf(1)) }
        val release = update.copy(versionCode = client.installedCode() + 1)
        assertThrows(IllegalStateException::class.java) { client.download(release) {} }
        assertNull(client.installFile("$digest.apk"))
        assertTrue(File(root, "app-updates").list().orEmpty().isEmpty())
    }

    @Test fun validChecksumDoesNotMakeAnUnrelatedApkInstallable() = withCache { context, root ->
        val apk = File(InstrumentationRegistry.getInstrumentation().context.applicationInfo.sourceDir)
        val checksum = MessageDigest.getInstance("SHA-256").digest(apk.readBytes()).toHexString()
        val client = ReleaseUpdateClient(context) { uri -> response(uri, apk.readBytes()) }
        val release = update.copy(versionCode = client.installedCode() + 1, sha256 = checksum, apkBytes = apk.length())
        assertThrows(IllegalStateException::class.java) { client.download(release) {} }
        assertNull(client.installFile("$checksum.apk"))
        assertTrue(File(root, "app-updates").list().orEmpty().isEmpty())
    }

    @Test fun setupDoesNotOfferUpdateChecks() {
        compose.setContent { AiSetupScreen(onFinish = {}) }

        compose.onNodeWithText(appText(R.string.j_start)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.update_check)).assertDoesNotExist()
    }

    @Test fun userSeesNotesBeforeDownloadAndCanCancelDuringTransfer() {
        val status = mutableStateOf<UpdateStatus?>(null)
        compose.setContent {
            MaterialTheme {
                AboutSettingsPage(PaddingValues(), onCheckUpdate = { status.value = UpdateStatus.Available(update, cached = false) })
                AppUpdateDialog(status.value, { status.value = UpdateStatus.Downloading(40) }, { status.value = null }, {})
            }
        }
        compose.onNodeWithText(appText(R.string.update_check)).performClick()
        compose.onNodeWithText(appText(R.string.update_available)).assertIsDisplayed()
        compose.onNodeWithText("• A new update").assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.update_download)).performClick()
        compose.onNodeWithText(appText(R.string.update_percent, 40)).assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.cancel)).performClick()
        compose.onNodeWithText(appText(R.string.update_downloading)).assertDoesNotExist()
    }

    @Test fun updateDialogKeepsWidthButHeightFollowsContent() {
        val status = mutableStateOf<UpdateStatus>(UpdateStatus.Checking)
        compose.setContent {
            MaterialTheme { AppUpdateDialog(status.value, {}, {}, {}) }
        }
        val initial = compose.onNodeWithTag("update_dialog").getUnclippedBoundsInRoot()
        listOf(
            UpdateStatus.Available(update, cached = false),
            UpdateStatus.Downloading(40),
            UpdateStatus.Verifying,
            UpdateStatus.Permission("update.apk", denied = true),
            UpdateStatus.Notice(R.string.update_current),
            UpdateStatus.Notice(R.string.update_apk_missing),
        ).forEach { next ->
            compose.runOnIdle { status.value = next }
            val bounds = compose.onNodeWithTag("update_dialog").getUnclippedBoundsInRoot()
            assertEquals(initial.right - initial.left, bounds.right - bounds.left)
        }
        val short = compose.onNodeWithTag("update_dialog").getUnclippedBoundsInRoot()
        compose.runOnIdle {
            status.value = UpdateStatus.Available(update.copy(notes = (1..20).joinToString("\n") { "- Update $it" }), cached = false)
        }
        val long = compose.onNodeWithTag("update_dialog").getUnclippedBoundsInRoot()
        assertEquals(initial.right - initial.left, long.right - long.left)
        assertTrue(long.bottom - long.top > short.bottom - short.top)
    }

    @Test fun aSharedCheckRestoresAnUnseenOfferWithoutAnotherRequest() = withCoordinator { context, scope ->
        val requests = AtomicInteger()
        val client = signedTestClient(context) { uri ->
            requests.incrementAndGet()
            updateResponse(uri)
        }
        val first = AppUpdateCoordinator(context, client, scope)
        val a = Any()
        val b = Any()
        onMain {
            first.resumeHost(a, focused = true, waitingForPermission = false)
            first.resumeHost(b, focused = true, waitingForPermission = false)
            assertSame(b, first.host.value)
            first.pauseHost(b)
            assertSame(a, first.host.value)
            first.pauseHost(a)
        }
        assertEquals(UpdateStatus.Available(update, cached = false), awaitStatus(first) { it is UpdateStatus.Available })
        val reopened = AppUpdateCoordinator(context, client, scope)
        onMain { reopened.resumeHost(Any(), focused = true, waitingForPermission = false) }
        assertEquals(UpdateStatus.Available(update, cached = false), awaitStatus(reopened) { it is UpdateStatus.Available })
        assertEquals(2, requests.get())
        onMain { reopened.dismiss() }
        assertFalse(context.getSharedPreferences("app_updates", Context.MODE_PRIVATE).contains("offer"))
    }

    @Test fun incompatibleSigningIsRejectedBeforeTheFirstRequest() = withCoordinator { context, scope ->
        val requests = AtomicInteger()
        val client = ReleaseUpdateClient(context, officialCertificate = "0".repeat(64)) { uri ->
            requests.incrementAndGet()
            updateResponse(uri)
        }
        val model = AppUpdateCoordinator(context, client, scope)
        onMain { model.check(manual = true) }
        assertEquals(UpdateStatus.Notice(R.string.update_unsupported_build), awaitStatus(model) { it is UpdateStatus.Notice })
        assertEquals(0, requests.get())
    }

    @Test fun cancellingAnActiveCheckDisconnectsEvenIfTheReadIgnoresInterrupts() = withCoordinator { context, scope ->
        val reading = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val client = signedTestClient(context) { uri ->
            object : HttpURLConnection(uri.toURL()) {
                override fun connect() = Unit
                override fun usingProxy() = false
                override fun disconnect() = disconnected.countDown()
                override fun getResponseCode(): Int {
                    reading.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                    while (System.nanoTime() < deadline && disconnected.count > 0) {
                        try { disconnected.await(100, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }
                    }
                    return HTTP_NOT_FOUND
                }
            }
        }
        val model = AppUpdateCoordinator(context, client, scope)
        onMain { model.check(manual = true) }
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        onMain { model.dismiss() }
        assertTrue(disconnected.await(3, TimeUnit.SECONDS))
        assertNull(model.status.value)
    }

    @Test fun dailyCheckPrunesExpiredFilesButDoesNotHashTheCurrentCandidate() = withCoordinator { context, scope ->
        val directory = File(context.cacheDir, "app-updates").apply { check(mkdir()) }
        val candidate = File(directory, "$digest.apk").apply { writeBytes(byteArrayOf(1)) }
        val expired = File(directory, "stale.apk").apply {
            writeBytes(byteArrayOf(2))
            check(setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(2)))
        }
        val client = signedTestClient(context, ::updateResponse)
        val model = AppUpdateCoordinator(context, client, scope)
        onMain { model.check() }
        val offer = awaitStatus(model) { it is UpdateStatus.Available }
        assertEquals(UpdateStatus.Available(update, cached = true), offer)
        assertFalse(expired.exists())
        assertTrue(candidate.exists())
        onMain { model.accept(offer as UpdateStatus.Available) }
        assertEquals(UpdateStatus.Available(update, cached = false), awaitStatus(model) { it == UpdateStatus.Available(update, cached = false) })
        assertFalse(candidate.exists())
    }

    @Test fun automaticOfferWaitsForTheCurrentModal() = withCoordinator { context, scope ->
        val model = AppUpdateCoordinator(context, signedTestClient(context, ::updateResponse), scope)
        val blocked = mutableStateOf(true)
        compose.setContent {
            val activity = checkNotNull(LocalActivity.current)
            MaterialTheme {
                if (blocked.value) AlertDialog(
                    onDismissRequest = { blocked.value = false },
                    title = { Text("Speech setup") },
                    confirmButton = { TextButton(onClick = { blocked.value = false }) { Text("Done with setup") } },
                )
                AppUpdateHost(activity, LocalLifecycleOwner.current.lifecycle, model, blockedByDialog = blocked.value)
            }
        }
        awaitStatus(model) { it is UpdateStatus.Available }
        compose.onNodeWithText("Speech setup").assertIsDisplayed()
        compose.onNodeWithText(appText(R.string.update_available)).assertDoesNotExist()
        compose.onNodeWithText("Done with setup").performClick()
        val offer = compose.onNodeWithText(appText(R.string.update_available))
        compose.waitUntil(5_000) { runCatching { offer.assertIsDisplayed() }.isSuccess }
    }

    @Test fun newerInstalledBuildClearsThePreviousUpdaterCache() = withCoordinator { context, scope ->
        val previousApk = File(context.cacheDir, "app-updates").apply { check(mkdir()) }
            .resolve("$digest.apk").apply { writeBytes(byteArrayOf(1)) }
        val client = signedTestClient(context) { uri -> response(uri, status = 404) }
        context.getSharedPreferences("app_updates", Context.MODE_PRIVATE).edit()
            .putLong("cache_version", client.installedCode() - 1).apply()
        val model = AppUpdateCoordinator(context, client, scope)
        onMain { model.check(manual = true) }
        assertEquals(UpdateStatus.Notice(R.string.update_not_published), awaitStatus(model) { it is UpdateStatus.Notice })
        assertFalse(previousApk.exists())
    }

    private fun release(prerelease: Boolean = false) = JSONObject()
        .put("tag_name", "v$version").put("draft", false).put("prerelease", prerelease).put("body", update.notes)
        .put("assets", JSONArray(listOf(asset("update.json", 256), asset("ADMH-$version.apk", 1))))

    private fun asset(name: String, bytes: Int) = JSONObject().put("name", name).put("size", bytes)
        .put("state", "uploaded").put("browser_download_url", origin + name)

    private fun metadata() = JSONObject().put("versionCode", 2000).put("versionName", version)
        .put("apkUrl", apkUrl.toString()).put("sha256", digest)

    private fun updateResponse(uri: URI): HttpURLConnection =
        response(uri, (if (uri.host == "api.github.com") release() else metadata()).toString().toByteArray())

    @Suppress("DEPRECATION")
    private fun signedTestClient(context: Context, connect: (URI) -> HttpURLConnection): ReleaseUpdateClient {
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val signature = checkNotNull(info.signingInfo).apkContentsSigners.single().toByteArray()
        val certificate = MessageDigest.getInstance("SHA-256").digest(signature).toHexString()
        return ReleaseUpdateClient(context, certificate, connect)
    }

    private fun awaitStatus(model: AppUpdateCoordinator, predicate: (UpdateStatus?) -> Boolean): UpdateStatus? = runBlocking {
        withTimeout(8000) { model.status.first(predicate) }
    }

    private fun onMain(action: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(action)

    private fun withCoordinator(test: (Context, CoroutineScope) -> Unit) = withCache { context, _ ->
        val preferenceName = "update-test-${UUID.randomUUID()}"
        val isolated = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int) = context.getSharedPreferences(preferenceName, mode)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            test(isolated, scope)
        } finally {
            scope.cancel()
            app.deleteSharedPreferences(preferenceName)
        }
    }

    private fun withCache(test: (Context, File) -> Unit) {
        val root = Files.createTempDirectory(app.cacheDir.toPath(), "update-test-").toFile()
        try {
            test(object : ContextWrapper(app) { override fun getCacheDir() = root }, root)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun response(uri: URI, payload: ByteArray = byteArrayOf(), status: Int = 200, location: String? = null) =
        object : HttpURLConnection(uri.toURL()) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = status
            override fun getHeaderField(name: String?) = location.takeIf { name == "Location" }
            override fun getInputStream() = payload.inputStream()
        }
}
