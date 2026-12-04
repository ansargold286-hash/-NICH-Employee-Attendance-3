package com.example.data.update

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.AppUpdateUiState
import com.example.ui.components.LogoUpdateBottomSheet
import com.example.ui.components.LogoUpdateSheetState
import com.example.ui.theme.NichAttendanceTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class GithubUpdateCheckerTest {

    @get:Rule
    val composeRule = createComposeRule()

    @org.junit.Before
    fun clearFileProviderCache() {
        runCatching {
            val cacheField = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
            cacheField.isAccessible = true
            (cacheField.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    @Test
    fun versionUpdateParser_parsesMetadataAndComparesVersionCodesCorrectly() {
        val raw = """
            {
              "latestVersionCode": 12,
              "latestVersionName": "v2.1.0",
              "packageId": "com.aistudio.nichattendance.bndjkp",
              "apkUrl": "https://github.com/nich-org/attendance/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk",
              "releaseNotes": "Standalone v2.1.0 package alignment"
            }
        """.trimIndent()

        val meta = VersionUpdateParser.parseVersionJson(raw)
        assertNotNull(meta)
        assertEquals(12, meta?.latestVersionCode)
        assertEquals("2.1.0", meta?.latestVersionName)
        assertEquals("com.aistudio.nichattendance.bndjkp", meta?.packageId)
        assertTrue(VersionUpdateParser.isUpdateAvailable(meta, currentVersionCode = 11))
        assertFalse(VersionUpdateParser.isUpdateAvailable(meta, currentVersionCode = 12))
        assertFalse(VersionUpdateParser.isUpdateAvailable(meta, currentVersionCode = 13))
        val semanticNewer = meta?.copy(latestVersionCode = 12, latestVersionName = "2.2.0")
        assertTrue(
            VersionUpdateParser.isUpdateAvailable(
                semanticNewer,
                currentVersionCode = 12,
                currentVersionName = "2.1.0"
            )
        )

        assertNull(VersionUpdateParser.parseVersionJson("""{"latestVersionCode": 0, "apkUrl": "invalid"}"""))
        assertFalse(VersionUpdateParser.isConfiguredVersionJsonUrl("https://github.com/OWNER/REPO/releases/download/latest-apk/version.json"))
        assertTrue(VersionUpdateParser.isConfiguredVersionJsonUrl("https://github.com/acme/nich/releases/download/latest-apk/version.json"))
        assertTrue(GithubUpdateManager(ApplicationProvider.getApplicationContext()).isConfigured())
    }

    @Test
    fun githubUpdateManager_checksVersionJsonAndDownloadsApkWithProgressAndFileProviderIntent() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeApkPayload = ("PK\u0003\u0004" + "MOCK_APK_BYTES_".repeat(200)).toByteArray(StandardCharsets.US_ASCII)

        val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        val versionJson = """
            {
              "latestVersionCode": 9,
              "latestVersionName": "3.1",
              "apkUrl": "$baseUrl/NICH-Attendance-3-v3.1-debug.apk",
              "releaseNotes": "Build v3.1 release"
            }
        """.trimIndent()

        val serverThread = Thread {
            serverSocket.use { srv ->
                repeat(2) {
                    val client = runCatching { srv.accept() }.getOrNull() ?: return@repeat
                    client.use { sock ->
                        val reader = sock.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val headerLine = reader.readLine()
                            if (headerLine.isNullOrEmpty()) break
                        }
                        val out = sock.getOutputStream()
                        if (requestLine.contains("version.json")) {
                            val bytes = versionJson.toByteArray(StandardCharsets.UTF_8)
                            out.write(
                                (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/json\r\n" +
                                        "Content-Length: ${bytes.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(StandardCharsets.US_ASCII)
                            )
                            out.write(bytes)
                        } else {
                            out.write(
                                (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/vnd.android.package-archive\r\n" +
                                        "Content-Length: ${fakeApkPayload.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(StandardCharsets.US_ASCII)
                            )
                            out.write(fakeApkPayload)
                        }
                        out.flush()
                    }
                }
            }
        }
        serverThread.start()

        try {
            val manager = GithubUpdateManager(
                context = context,
                versionJsonUrlProvider = { "$baseUrl/version.json" },
                currentVersionCodeProvider = { 2 }
            )
            val available = manager.checkForUpdate()
            assertNotNull(available)
            assertEquals(9, available?.latestVersionCode)
            assertEquals("3.1", available?.latestVersionName)

            val progressUpdates = mutableListOf<Int>()
            val downloadResult = manager.downloadApk(
                apkUrl = available!!.apkUrl,
                versionName = available.latestVersionName
            ) { percent, _, _ ->
                progressUpdates += percent
            }

            assertTrue(downloadResult.isSuccess)
            val downloadedFile: File = downloadResult.getOrThrow()
            try {
                assertTrue(downloadedFile.exists())
                assertEquals(fakeApkPayload.size.toLong(), downloadedFile.length())
                assertTrue(progressUpdates.any { it == 100 })

                val installIntent = manager.buildInstallApkIntent(downloadedFile)
                assertEquals(Intent.ACTION_VIEW, installIntent.action)
                assertEquals(GithubUpdateManager.APK_MIME_TYPE, installIntent.type)
                assertTrue((installIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
                assertEquals("content", installIntent.data?.scheme)
                assertTrue(installIntent.data.toString().contains("fileprovider"))
            } finally {
                downloadedFile.delete()
            }
        } finally {
            runCatching { serverSocket.close() }
        }
    }

    @Test
    fun githubUpdateManager_rejectsCorruptNonZipApkPayload() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val htmlErrorPayload = "<html><body>404 Not Found on GitHub</body></html>".repeat(12)
            .toByteArray(StandardCharsets.UTF_8)

        val serverSocket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        val serverThread = Thread {
            serverSocket.use { srv ->
                val client = runCatching { srv.accept() }.getOrNull() ?: return@use
                client.use { sock ->
                    val reader = sock.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                    while (true) {
                        val headerLine = reader.readLine()
                        if (headerLine.isNullOrEmpty()) break
                    }
                    val out = sock.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: text/html\r\n" +
                                "Content-Length: ${htmlErrorPayload.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(StandardCharsets.US_ASCII)
                    )
                    out.write(htmlErrorPayload)
                    out.flush()
                }
            }
        }
        serverThread.start()

        try {
            val manager = GithubUpdateManager(context = context)
            val result = manager.downloadApk(
                apkUrl = "$baseUrl/corrupt.apk",
                versionName = "2.1"
            ) { _, _, _ -> }
            assertTrue(result.isFailure)
            assertTrue(
                result.exceptionOrNull()?.message.orEmpty().contains("not a valid Android APK")
            )
            val missingCompat = manager.verifyApkCompatibility(File(context.cacheDir, "does_not_exist.apk"))
            assertNotNull(missingCompat)
        } finally {
            runCatching { serverSocket.close() }
        }
    }

    @Test
    fun appUpdateDialog_displaysBilingualPromptAndDownloadUpdateButton() {
        val clicks = AtomicInteger(0)
        val meta = VersionMetadata(
            latestVersionCode = 5,
            latestVersionName = "2.5",
            apkUrl = "https://github.com/acme/repo/releases/download/latest-apk/app.apk",
            releaseNotes = "Accurate CNIC name & live-photo-only verification card."
        )

        composeRule.setContent {
            NichAttendanceTheme {
                AppUpdateDialog(
                    state = AppUpdateUiState.Available(meta),
                    onDownloadUpdate = { clicks.incrementAndGet() },
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("نئی اپڈیٹ آ گئی ہے! براہ کرم ایپ اپڈیٹ کریں (New update available — please update the app)")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("download_update_button").assertIsDisplayed()
        composeRule.onNodeWithText("Download Update").assertIsDisplayed()
        composeRule.onNodeWithTag("download_update_button").performClick()
        assertEquals(1, clicks.get())
    }

    @Test
    fun logoUpdateBottomSheet_showsBottomUpdateButtonWhenAvailableAndInAppProgress() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safety = GithubUpdateManager(context).validateStaticSafetyConfig()
        val updateClicks = AtomicInteger(0)
        val meta = VersionMetadata(
            latestVersionCode = 4,
            latestVersionName = "2.2",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.2-debug.apk",
            releaseNotes = "v2.2 stability patch."
        )

        composeRule.setContent {
            NichAttendanceTheme {
                LogoUpdateBottomSheet(
                    state = LogoUpdateSheetState.UpdateAvailable(meta, safety),
                    onStartUpdateDownload = { updateClicks.incrementAndGet() },
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = {},
                    onRecheckUpdates = {},
                    onOpenStoreLink = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("logo_update_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_update_available_card").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_update_button").assertIsDisplayed()
        composeRule.onNodeWithText("Update").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_update_button").performClick()
        assertEquals(1, updateClicks.get())
    }

    @Test
    fun logoUpdateBottomSheet_showsPreviousAndCurrentUpdateDetailsWhenNoUpdateAvailable() {
        val meta = VersionMetadata(
            latestVersionCode = 12,
            latestVersionName = "2.1.0",
            packageId = "com.aistudio.nichattendance.bndjkp",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk",
            releaseNotes = "v2.1.0 (Build 12): Current release."
        )
        val safety = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 12,
            currentVersionName = "2.1.0",
            parsedMetadata = meta,
            httpStatusCode = 200,
            activePackageId = "com.aistudio.nichattendance.bndjkp",
            expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
        )

        composeRule.setContent {
            NichAttendanceTheme {
                LogoUpdateBottomSheet(
                    state = LogoUpdateSheetState.UpToDate(
                        remoteMetadata = meta,
                        safetyReport = safety
                    ),
                    onStartUpdateDownload = {},
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = {},
                    onRecheckUpdates = {},
                    onOpenStoreLink = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("logo_update_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_up_to_date_details").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_update_button").assertDoesNotExist()
        composeRule.onNodeWithText("Current Release • v2.1.0 (Build 12)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.9 (Build 11)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.8 (Build 10)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.7 (Build 9)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.6 (Build 8)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.5 (Build 7)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.4 (Build 6)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.3 (Build 5)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.2 (Build 4)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.1 (Build 3)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Previous Update • v2.0 (Build 2)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText(
            "Package: com.aistudio.nichattendance.bndjkp • Store: ${GithubUpdateManager.AS_PLUS_STORE_URL}"
        ).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("logo_recheck_updates_button").assertIsDisplayed()
    }

    @Test
    fun versionUpdateParser_derivesAndParsesGitHubReleaseApiFallbackWithoutCustomBackend() {
        val apiUrl = VersionUpdateParser.deriveGitHubLatestReleaseApiUrl(
            "https://github.com/asplus-limited/nich-attendance-3/releases/download/latest-apk/version.json"
        )
        assertEquals(
            "https://api.github.com/repos/asplus-limited/nich-attendance-3/releases/latest",
            apiUrl
        )
        assertNull(
            VersionUpdateParser.deriveGitHubLatestReleaseApiUrl(
                "https://github.com/OWNER/REPO/releases/download/latest-apk/version.json"
            )
        )

        val releaseJson = """
            {
              "tag_name": "v2.2",
              "body": "versionCode: 4\nIncludes instant badge sync.",
              "assets": [
                {
                  "name": "NICH-Attendance-3-v2.2-debug.apk",
                  "browser_download_url": "https://github.com/asplus-limited/nich-attendance-3/releases/download/v2.2/NICH-Attendance-3-v2.2-debug.apk"
                }
              ]
            }
        """.trimIndent()
        val parsed = VersionUpdateParser.parseGitHubReleaseApiJson(releaseJson, currentVersionCode = 3)
        assertNotNull(parsed)
        assertEquals(4, parsed?.latestVersionCode)
        assertEquals("2.2", parsed?.latestVersionName)
        assertTrue(parsed?.apkUrl.orEmpty().endsWith("NICH-Attendance-3-v2.2-debug.apk"))
    }

    @Test
    fun githubUpdateManager_cleansUpPartialTempFileWhenNetworkDisconnectsMidDownload() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val partialChunk = ("PK\u0003\u0004" + "PARTIAL").toByteArray(StandardCharsets.US_ASCII)

        val serverSocket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        val serverThread = Thread {
            serverSocket.use { srv ->
                val client = runCatching { srv.accept() }.getOrNull() ?: return@use
                client.use { sock ->
                    val reader = sock.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                    while (true) {
                        val headerLine = reader.readLine()
                        if (headerLine.isNullOrEmpty()) break
                    }
                    val out = sock.getOutputStream()
                    // Advertise 50,000 bytes Content-Length then close stream prematurely after tiny chunk
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/vnd.android.package-archive\r\n" +
                                "Content-Length: 50000\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(StandardCharsets.US_ASCII)
                    )
                    out.write(partialChunk)
                    out.flush()
                }
            }
        }
        serverThread.start()

        try {
            val manager = GithubUpdateManager(context = context)
            val result = manager.downloadApk(
                apkUrl = "$baseUrl/incomplete.apk",
                versionName = "2.1"
            ) { _, _, _ -> }
            assertTrue(result.isFailure)
            val errMsg = result.exceptionOrNull()?.message.orEmpty()
            assertTrue(errMsg.contains("دوبارہ کوشش کریں"))

            val updatesDir = File(context.cacheDir, GithubUpdateManager.APK_UPDATES_DIR)
            val leftoverFiles = updatesDir.listFiles().orEmpty()
            assertTrue("Expected incomplete temp/apk files to be deleted", leftoverFiles.isEmpty())
        } finally {
            runCatching { serverSocket.close() }
        }
    }

    @Test
    fun logoUpdateBottomSheet_errorStateShowsBilingualWarningAndWorkingRetryButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safety = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 3,
            currentVersionName = "2.1",
            networkError = "Connection timed out"
        )
        val retryClicks = AtomicInteger(0)
        val meta = VersionMetadata(
            latestVersionCode = 4,
            latestVersionName = "2.2",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.2-debug.apk"
        )

        composeRule.setContent {
            NichAttendanceTheme {
                LogoUpdateBottomSheet(
                    state = LogoUpdateSheetState.Error(
                        metadata = meta,
                        message = VersionUpdateParser.formatBilingualNetworkError("Connection timed out"),
                        safetyReport = safety
                    ),
                    onStartUpdateDownload = { retryClicks.incrementAndGet() },
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = {},
                    onRecheckUpdates = {},
                    onOpenStoreLink = {},
                    onDismiss = {}
                )
            }
        }

        composeRule.onNodeWithTag("logo_update_error_card").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_retry_button").assertIsDisplayed()
        composeRule.onNodeWithText("Retry").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_retry_button").performClick()
        assertEquals(1, retryClicks.get())
    }

    @Test
    fun uninstallFirstFlow_blocksDirectInstallWhenPresentHandlesCancelAndActivatesInstallAfterUninstall() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val updatesDir = File(context.cacheDir, GithubUpdateManager.APK_UPDATES_DIR).apply { mkdirs() }
        val apkFile = File(updatesDir, "NICH-Attendance-3-v2.1.0.apk").apply {
            writeBytes(("PK\u0003\u0004" + "VALID_APK_PAYLOAD_".repeat(20)).toByteArray(StandardCharsets.US_ASCII))
        }
        var oldInstalled = true
        val manager = GithubUpdateManager(
            context = context,
            targetPackageNameProvider = { "com.aistudio.nichattendance.bndjkp" },
            installedPackageChecker = { oldInstalled }
        )

        try {
            assertTrue(manager.isExistingPackageInstalled())
            assertNull(manager.verifyApkIntegrity(apkFile))

            val meta = VersionMetadata(
                latestVersionCode = 12,
                latestVersionName = "2.1.0",
                packageId = "com.aistudio.nichattendance.bndjkp",
                apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk"
            )
            val uninstallClicks = AtomicInteger(0)
            val recheckClicks = AtomicInteger(0)
            val installClicks = AtomicInteger(0)

            var dialogState: AppUpdateUiState by androidx.compose.runtime.mutableStateOf(
                AppUpdateUiState.NeedsUninstallOldApp(
                    metadata = meta,
                    apkFile = apkFile,
                    uninstallCancelled = true,
                    statusMessage = "Uninstallation was cancelled or the old app is still installed."
                )
            )

            composeRule.setContent {
                NichAttendanceTheme {
                    AppUpdateDialog(
                        state = dialogState,
                        onDownloadUpdate = {},
                        onRequestInstallPermission = {},
                        onInstallDownloadedApk = { installClicks.incrementAndGet() },
                        onDismiss = {},
                        onUninstallOldApp = { _, _ -> uninstallClicks.incrementAndGet() },
                        onRecheckUninstallStatus = { _, _ ->
                            recheckClicks.incrementAndGet()
                            oldInstalled = false
                            if (!manager.isExistingPackageInstalled()) {
                                dialogState = AppUpdateUiState.ReadyToInstall(meta, apkFile)
                            }
                        }
                    )
                }
            }

            composeRule.onNodeWithTag("uninstall_old_app_prompt").assertIsDisplayed()
            composeRule.onNodeWithTag("uninstall_old_app_button").assertIsDisplayed()
            composeRule.onNodeWithTag("install_downloaded_apk_button").assertDoesNotExist()
            composeRule.onNodeWithTag("uninstall_old_app_button").performClick()
            assertEquals(1, uninstallClicks.get())

            // Simulate user finished uninstalling -> Verify Uninstalled activates Install Update Now
            composeRule.onNodeWithTag("recheck_uninstall_button").performClick()
            composeRule.waitForIdle()
            assertEquals(1, recheckClicks.get())
            assertNull(manager.verifyApkCompatibility(apkFile))

            composeRule.onNodeWithTag("install_downloaded_apk_button").assertIsDisplayed()
            composeRule.onNodeWithTag("install_downloaded_apk_button").performClick()
            assertEquals(1, installClicks.get())

            val installIntent = manager.buildInstallApkIntent(apkFile)
            assertEquals(Intent.ACTION_VIEW, installIntent.action)
            assertTrue(installIntent.data.toString().contains("com.aistudio.nichattendance.bndjkp.fileprovider"))
        } finally {
            apkFile.delete()
        }
    }

    @Test
    fun logoUpdateBottomSheet_uninstallFirstStateShowsUninstallAndRecheckThenInstallButton() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val safety = GithubUpdateManager(context).validateStaticSafetyConfig()
        val meta = VersionMetadata(
            latestVersionCode = 12,
            latestVersionName = "2.1.0",
            packageId = "com.aistudio.nichattendance.bndjkp",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk"
        )
        val dummyApk = File(context.cacheDir, "dummy_v210.apk")
        val uninstallClicks = AtomicInteger(0)
        val installClicks = AtomicInteger(0)

        var sheetState: LogoUpdateSheetState by androidx.compose.runtime.mutableStateOf(
            LogoUpdateSheetState.NeedsUninstallOldApp(
                metadata = meta,
                apkFile = dummyApk,
                safetyReport = safety
            )
        )

        composeRule.setContent {
            NichAttendanceTheme {
                LogoUpdateBottomSheet(
                    state = sheetState,
                    onStartUpdateDownload = {},
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = { installClicks.incrementAndGet() },
                    onRecheckUpdates = {},
                    onOpenStoreLink = {},
                    onDismiss = {},
                    onUninstallOldApp = { _, _ -> uninstallClicks.incrementAndGet() },
                    onRecheckUninstallStatus = { _, _ ->
                        sheetState = LogoUpdateSheetState.ReadyToInstall(meta, dummyApk, safety)
                    }
                )
            }
        }

        composeRule.onNodeWithTag("logo_uninstall_old_app_card").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_uninstall_old_app_button").performClick()
        assertEquals(1, uninstallClicks.get())

        composeRule.onNodeWithTag("logo_recheck_uninstall_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("logo_install_apk_button").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_install_apk_button").performClick()
        assertEquals(1, installClicks.get())
    }

    @Test
    fun checkForUpdateWithSafety_promptsNewerGithubReleaseEvenWithNewStandalonePackageId() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val serverSocket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        val remoteJson = """
            {
              "latestVersionCode": 13,
              "latestVersionName": "2.2.0",
              "packageId": "com.aistudio.nichattendance.newpkg",
              "apkUrl": "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.2.0-debug.apk",
              "releaseNotes": "v2.2.0 update on GitHub"
            }
        """.trimIndent()
        val serverThread = Thread {
            serverSocket.use { srv ->
                val client = runCatching { srv.accept() }.getOrNull() ?: return@use
                client.use { sock ->
                    val reader = sock.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                    while (true) {
                        val headerLine = reader.readLine()
                        if (headerLine.isNullOrEmpty()) break
                    }
                    val bytes = remoteJson.toByteArray(StandardCharsets.UTF_8)
                    val out = sock.getOutputStream()
                    out.write(
                        (
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/json\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(StandardCharsets.US_ASCII)
                    )
                    out.write(bytes)
                    out.flush()
                }
            }
        }
        serverThread.start()

        try {
            val manager = GithubUpdateManager(
                context = context,
                versionJsonUrlProvider = { "$baseUrl/version.json" },
                currentVersionCodeProvider = { 12 },
                currentVersionNameProvider = { "2.1.0" },
                targetPackageNameProvider = { "com.aistudio.nichattendance.bndjkp" }
            )
            val outcome = manager.checkForUpdateWithSafety()
            assertNotNull(outcome.availableUpdate)
            assertEquals(13, outcome.availableUpdate?.latestVersionCode)
            assertEquals("2.2.0", outcome.availableUpdate?.latestVersionName)
            assertEquals("com.aistudio.nichattendance.newpkg", outcome.availableUpdate?.packageId)
            assertFalse(outcome.safetyReport.isPackageIdAligned)
            assertTrue(outcome.safetyReport.warnings.any { it.contains("GitHub Package Mismatch") })
        } finally {
            runCatching { serverSocket.close() }
        }
    }

    @Test
    fun parseGitHubReleaseApiJson_picksHighestVersionApkWhenOldApksExistAndAvoidsSameVersionFalseLoop() {
        val multiAssetReleaseJson = """
            {
              "tag_name": "latest-apk",
              "body": "## NICH Employee Attendance 3 v2.10\nBuild 12\npackageId: com.aistudio.nichattendance.bndjkp",
              "assets": [
                {
                  "name": "NICH-Attendance-3-v2.5-debug.apk",
                  "updated_at": "2026-12-01T10:00:00Z",
                  "browser_download_url": "https://github.com/ansargold286/nich/releases/download/latest-apk/NICH-Attendance-3-v2.5-debug.apk"
                },
                {
                  "name": "NICH-Attendance-3-v2.10-debug.apk",
                  "updated_at": "2026-12-04T12:00:00Z",
                  "browser_download_url": "https://github.com/ansargold286/nich/releases/download/latest-apk/NICH-Attendance-3-v2.10-debug.apk"
                },
                {
                  "name": "NICH-Attendance-3-v2.9-debug.apk",
                  "updated_at": "2026-12-03T12:00:00Z",
                  "browser_download_url": "https://github.com/ansargold286/nich/releases/download/latest-apk/NICH-Attendance-3-v2.9-debug.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = VersionUpdateParser.parseGitHubReleaseApiJson(multiAssetReleaseJson, currentVersionCode = 11)
        assertNotNull(parsed)
        assertEquals("2.10", parsed?.latestVersionName)
        assertEquals(12, parsed?.latestVersionCode)
        assertEquals("com.aistudio.nichattendance.bndjkp", parsed?.packageId)
        assertTrue(parsed?.apkUrl.orEmpty().endsWith("NICH-Attendance-3-v2.10-debug.apk"))
        assertTrue(VersionUpdateParser.isUpdateAvailable(parsed, currentVersionCode = 11, currentVersionName = "2.9"))

        // Same version v2.9 without explicit versionCode in body must NOT false-loop
        val sameVersionReleaseJson = """
            {
              "tag_name": "latest-apk",
              "body": "Latest build v2.9",
              "assets": [
                {
                  "name": "NICH-Attendance-3-v2.9-debug.apk",
                  "browser_download_url": "https://github.com/ansargold286/nich/releases/download/latest-apk/NICH-Attendance-3-v2.9-debug.apk"
                }
              ]
            }
        """.trimIndent()
        val sameParsed = VersionUpdateParser.parseGitHubReleaseApiJson(sameVersionReleaseJson, currentVersionCode = 11)
        assertNotNull(sameParsed)
        assertEquals(11, sameParsed?.latestVersionCode)
        assertFalse(VersionUpdateParser.isUpdateAvailable(sameParsed, currentVersionCode = 11, currentVersionName = "2.9"))
    }

    @Test
    fun parseGitHubReleasesListJson_andCacheBusterWorkAcrossTaggedReleases() {
        val listJson = """
            [
              {
                "tag_name": "v3.1",
                "draft": true,
                "assets": [
                  {
                    "name": "NICH-Attendance-3-v3.1-debug.apk",
                    "browser_download_url": "https://github.com/ansargold286/nich/releases/download/v3.1/NICH-Attendance-3-v3.1-debug.apk"
                  }
                ]
              },
              {
                "tag_name": "v2.9",
                "draft": false,
                "body": "versionCode: 11\npackageId: com.aistudio.nichattendance.qvmwtb",
                "assets": [
                  {
                    "name": "NICH-Attendance-3-v2.9-debug.apk",
                    "browser_download_url": "https://github.com/ansargold286/nich/releases/download/v2.9/NICH-Attendance-3-v2.9-debug.apk"
                  }
                ]
              },
              {
                "tag_name": "v2.1.0",
                "draft": false,
                "body": "versionCode: 12\npackageId: com.aistudio.nichattendance.bndjkp",
                "assets": [
                  {
                    "name": "NICH-Attendance-3-v2.1.0-debug.apk",
                    "browser_download_url": "https://github.com/ansargold286/nich/releases/download/v2.1.0/NICH-Attendance-3-v2.1.0-debug.apk"
                  }
                ]
              }
            ]
        """.trimIndent()
        val best = VersionUpdateParser.parseGitHubReleasesListJson(
            rawJson = listJson,
            currentVersionCode = 11,
            currentVersionName = "2.9"
        )
        assertNotNull(best)
        assertEquals("2.1.0", best?.latestVersionName)
        assertEquals(12, best?.latestVersionCode)
        assertEquals("com.aistudio.nichattendance.bndjkp", best?.packageId)

        assertEquals(
            "https://github.com/ansargold286/nich/releases/download/latest-apk/version.json?_cb=12345",
            VersionUpdateParser.appendCacheBusterIfRemoteHttps(
                "https://github.com/ansargold286/nich/releases/download/latest-apk/version.json",
                cacheToken = 12345L
            )
        )
        assertEquals(
            "http://127.0.0.1:8080/version.json",
            VersionUpdateParser.appendCacheBusterIfRemoteHttps("http://127.0.0.1:8080/version.json", cacheToken = 12345L)
        )
    }

    @Test
    fun olderInstalledApp_detectsBumpedGithubReleasePromptsInAppAndCompletesDownloadFlow() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bumpedApkBytes = ("PK\u0003\u0004" + "NICH_V210_BUMPED_APK_".repeat(40)).toByteArray(StandardCharsets.US_ASCII)
        val serverSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        val bumpedVersionJson = """
            {
              "latestVersionCode": 12,
              "latestVersionName": "2.1.0",
              "packageId": "com.aistudio.nichattendance.bndjkp",
              "apkUrl": "$baseUrl/NICH-Attendance-3-v2.1.0-debug.apk",
              "releaseNotes": "Bumped v2.1.0 release verified for in-app upgrade prompt."
            }
        """.trimIndent()

        val serverThread = Thread {
            serverSocket.use { srv ->
                repeat(2) {
                    val client = runCatching { srv.accept() }.getOrNull() ?: return@repeat
                    client.use { sock ->
                        val reader = sock.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val headerLine = reader.readLine()
                            if (headerLine.isNullOrEmpty()) break
                        }
                        val out = sock.getOutputStream()
                        if (requestLine.contains("version.json")) {
                            val bytes = bumpedVersionJson.toByteArray(StandardCharsets.UTF_8)
                            out.write(
                                (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/json\r\n" +
                                        "Content-Length: ${bytes.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(StandardCharsets.US_ASCII)
                            )
                            out.write(bytes)
                        } else {
                            out.write(
                                (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: application/vnd.android.package-archive\r\n" +
                                        "Content-Length: ${bumpedApkBytes.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(StandardCharsets.US_ASCII)
                            )
                            out.write(bumpedApkBytes)
                        }
                        out.flush()
                    }
                }
            }
        }
        serverThread.start()

        var downloadedFile: File? = null
        try {
            // Simulate older installed build (v2.9 / Build 11 / qvmwtb) checking against bumped v2.1.0 / Build 12
            val olderAppManager = GithubUpdateManager(
                context = context,
                versionJsonUrlProvider = { "$baseUrl/version.json" },
                currentVersionCodeProvider = { 11 },
                currentVersionNameProvider = { "2.9" },
                targetPackageNameProvider = { "com.aistudio.nichattendance.qvmwtb" },
                installedPackageChecker = { pkg -> pkg == "com.aistudio.nichattendance.qvmwtb" }
            )

            val outcome = olderAppManager.checkForUpdateWithSafety()
            val detected = outcome.availableUpdate
            assertNotNull("Older installed v2.9 build must detect newly released v2.1.0 update", detected)
            assertEquals(12, detected?.latestVersionCode)
            assertEquals("2.1.0", detected?.latestVersionName)

            var uiState: AppUpdateUiState by androidx.compose.runtime.mutableStateOf(
                AppUpdateUiState.Available(detected!!)
            )
            val downloadResult = olderAppManager.downloadApk(
                apkUrl = detected!!.apkUrl,
                versionName = detected.latestVersionName,
                expectedPackageOverride = detected.packageId
            ) { _, _, _ -> }
            assertTrue(downloadResult.isSuccess)
            downloadedFile = downloadResult.getOrThrow()

            composeRule.setContent {
                NichAttendanceTheme {
                    AppUpdateDialog(
                        state = uiState,
                        safetyReport = outcome.safetyReport,
                        onDownloadUpdate = {
                            uiState = if (olderAppManager.isExistingPackageInstalled(detected.packageId)) {
                                AppUpdateUiState.NeedsUninstallOldApp(detected, downloadedFile!!)
                            } else {
                                AppUpdateUiState.ReadyToInstall(detected, downloadedFile!!)
                            }
                        },
                        onRequestInstallPermission = {},
                        onInstallDownloadedApk = {},
                        onDismiss = {}
                    )
                }
            }

            composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
            composeRule.onNodeWithText(
                "نئی اپڈیٹ آ گئی ہے! براہ کرم ایپ اپڈیٹ کریں (New update available — please update the app)"
            ).assertIsDisplayed()
            composeRule.onNodeWithTag("download_update_button").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("install_downloaded_apk_button").assertIsDisplayed()
        } finally {
            downloadedFile?.delete()
            runCatching { serverSocket.close() }
        }
    }
}
