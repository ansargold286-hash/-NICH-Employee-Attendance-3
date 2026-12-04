package com.example.data.update

import android.app.NotificationManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.R
import com.example.ui.components.MandatoryReinstallDialog
import com.example.ui.screens.TerminalDashboardScreen
import com.example.ui.theme.NichAttendanceTheme
import com.example.ui.viewmodel.TerminalUiPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class GithubAndMandatoryUpdateTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("nich_mandatory_15day_update_prefs", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @Test
    fun v210ReleaseConfig_updatesVersionToV210WithPackageIdAndClearUninstallIntent() {
        assertEquals("com.aistudio.nichattendance.bndjkp", BuildConfig.APPLICATION_ID)
        assertEquals("2.1.0", BuildConfig.VERSION_NAME)
        assertEquals(12, BuildConfig.VERSION_CODE)
        assertEquals("com.aistudio.nichattendance.bndjkp", VersionUpdateParser.EXPECTED_PACKAGE_ID)
        assertEquals(BuildConfig.VERSION_CODE, GithubUpdateManager.RELEASE_HISTORY.first().versionCode)
        assertEquals(BuildConfig.VERSION_NAME, GithubUpdateManager.RELEASE_HISTORY.first().versionName)

        val uninstallIntent = GithubUpdateManager(context).buildUninstallOldAppIntent(forActivityResult = true)
        assertTrue(
            uninstallIntent.action == android.content.Intent.ACTION_DELETE ||
                uninstallIntent.action == android.content.Intent.ACTION_UNINSTALL_PACKAGE
        )
        assertEquals("package:com.aistudio.nichattendance.bndjkp", uninstallIntent.dataString)
        assertTrue(uninstallIntent.getBooleanExtra(android.content.Intent.EXTRA_RETURN_RESULT, false))
    }

    @Test
    fun githubSafetyCheck_flagsInvalidEndpointsStaleReleasesAndVerifiesValidSync() {
        val validMeta = VersionMetadata(
            latestVersionCode = 12,
            latestVersionName = "2.1.0",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk",
            packageId = "com.aistudio.nichattendance.bndjkp"
        )
        val verified = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 12,
            currentVersionName = "2.1.0",
            parsedMetadata = validMeta,
            httpStatusCode = 200,
            activePackageId = "com.aistudio.nichattendance.bndjkp",
            expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
        )
        assertEquals(GitHubSafetySeverity.VERIFIED, verified.severity)
        assertTrue(verified.isVersionJsonUrlValid)
        assertTrue(verified.isStoreUrlValid)
        assertTrue(verified.isReleaseSynced)
        assertTrue(verified.isPackageIdAligned)
        assertFalse(verified.hasIssues)
        assertTrue(verified.headline.contains("com.aistudio.nichattendance.bndjkp"))

        val packageMismatch = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 12,
            currentVersionName = "2.1.0",
            parsedMetadata = validMeta.copy(packageId = "com.aistudio.nichattendance.qvmwtb"),
            httpStatusCode = 200,
            activePackageId = "com.aistudio.nichattendance.bndjkp",
            expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
        )
        assertEquals(GitHubSafetySeverity.WARNING, packageMismatch.severity)
        assertFalse(packageMismatch.isPackageIdAligned)
        assertFalse(packageMismatch.isReleaseSynced)
        assertTrue(packageMismatch.warnings.any { it.contains("GitHub Package Mismatch") })

        val staleRelease = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 13,
            currentVersionName = "2.2.0",
            parsedMetadata = validMeta,
            httpStatusCode = 200
        )
        assertEquals(GitHubSafetySeverity.WARNING, staleRelease.severity)
        assertFalse(staleRelease.isReleaseSynced)
        assertTrue(staleRelease.warnings.any { it.contains("ahead of GitHub release") })

        val missingRelease = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 3,
            currentVersionName = "2.1",
            httpStatusCode = 404
        )
        assertEquals(GitHubSafetySeverity.WARNING, missingRelease.severity)
        assertTrue(missingRelease.warnings.any { it.contains("HTTP 404") })

        val privateRepoBlock = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 3,
            currentVersionName = "2.1",
            httpStatusCode = 403
        )
        assertEquals(GitHubSafetySeverity.WARNING, privateRepoBlock.severity)
        assertTrue(privateRepoBlock.warnings.any { it.contains("Private") })

        val filenameMismatch = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = GithubUpdateManager.DEFAULT_VERSION_JSON_URL,
            storeUrl = GithubUpdateManager.AS_PLUS_STORE_URL,
            currentVersionCode = 3,
            currentVersionName = "2.1",
            parsedMetadata = VersionMetadata(
                latestVersionCode = 3,
                latestVersionName = "2.1",
                apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.0-debug.apk"
            ),
            httpStatusCode = 200
        )
        assertEquals(GitHubSafetySeverity.WARNING, filenameMismatch.severity)
        assertTrue(filenameMismatch.warnings.any { it.contains("does not match APK filename") })

        val placeholderError = VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = "https://github.com/OWNER/REPO/releases/download/latest-apk/version.json",
            storeUrl = "http://invalid-store.example.com",
            currentVersionCode = 3,
            currentVersionName = "2.1"
        )
        assertEquals(GitHubSafetySeverity.ERROR, placeholderError.severity)
        assertFalse(placeholderError.isVersionJsonUrlValid)
        assertFalse(placeholderError.isStoreUrlValid)
    }

    @Test
    fun mandatoryCycleManager_triggersAtExact15DayMidnightPostsNotificationAndResetsOnReinstall() {
        val tz = TimeZone.getTimeZone("UTC")
        val installCal = Calendar.getInstance(tz).apply {
            clear()
            set(2026, Calendar.NOVEMBER, 1, 14, 25, 0)
        }
        val expectedMidnight = Calendar.getInstance(tz).apply {
            clear()
            set(2026, Calendar.NOVEMBER, 16, 0, 0, 0)
        }

        val computedTrigger = MandatoryUpdateCycleManager.computeNextMidnight15DayTriggerMillis(
            installTimeMs = installCal.timeInMillis,
            timeZone = tz
        )
        assertEquals(expectedMidnight.timeInMillis, computedTrigger)

        val currentClock = AtomicLong(expectedMidnight.timeInMillis - 60_000L) // 23:59 on Day 14
        val installTime = AtomicLong(installCal.timeInMillis)

        val manager = MandatoryUpdateCycleManager(
            context = context,
            nowProvider = { currentClock.get() },
            timeZoneProvider = { tz },
            packageInstallTimeProvider = { installTime.get() },
            currentVersionCodeProvider = { 3 }
        )

        val beforeMidnight = manager.evaluateAndSyncCycle()
        assertFalse(beforeMidnight.isMandatoryReinstallDue)

        // Advance to exact 12:00 AM midnight on Day 15
        currentClock.set(expectedMidnight.timeInMillis)
        val atMidnight = manager.evaluateAndSyncCycle()
        assertTrue(atMidnight.isMandatoryReinstallDue)
        assertEquals(14, atMidnight.daysElapsedSinceInstall)

        // Intent directs straight to AS Plus Store link
        val storeIntent = manager.buildStoreUpdateIntent()
        assertEquals(GithubUpdateManager.AS_PLUS_STORE_URL, storeIntent.dataString)

        // Status bar notification posts cleanly with Store Update action
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(manager.showMandatoryUpdateNotification(forceRepost = true))
        val notifManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val postedNotifs = shadowOf(notifManager).allNotifications
        assertTrue(postedNotifs.isNotEmpty())

        // Reinstall with new installation timestamp must reset and clear the due flag for a fresh 15 days
        installTime.set(expectedMidnight.timeInMillis + 3_600_000L)
        currentClock.set(expectedMidnight.timeInMillis + 3_605_000L)
        val afterReinstall = manager.evaluateAndSyncCycle()
        assertTrue(afterReinstall.wasFreshInstallReset)
        assertFalse(afterReinstall.isMandatoryReinstallDue)
    }

    @Test
    fun mandatoryReinstallDialog_showsBilingualUrduEnglishPromptAndRedirectsToAsPlusStore() {
        val clicks = AtomicInteger(0)

        composeRule.setContent {
            NichAttendanceTheme {
                MandatoryReinstallDialog(
                    visible = true,
                    daysElapsedSinceInstall = 15,
                    onOpenStoreUpdate = { clicks.incrementAndGet() },
                    safetyReport = GithubUpdateManager(context).validateStaticSafetyConfig()
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mandatory_reinstall_dialog").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.mandatory_reinstall_title_ur)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.mandatory_reinstall_title_en)).assertIsDisplayed()
        composeRule.onNodeWithText(GithubUpdateManager.AS_PLUS_STORE_URL).assertIsDisplayed()
        composeRule.onNodeWithTag("dismiss_update_button").assertDoesNotExist()

        composeRule.onNodeWithTag("mandatory_store_update_button").assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.mandatory_update_cta)).assertIsDisplayed()
        composeRule.onNodeWithTag("mandatory_store_update_button").performClick()
        assertEquals(1, clicks.get())
    }

    @Test
    fun terminalDashboard_tappingAppLogoTriggersInAppUpdateCheck() {
        val logoClicks = AtomicInteger(0)

        composeRule.setContent {
            NichAttendanceTheme {
                TerminalDashboardScreen(
                    terminalPhase = TerminalUiPhase.Scanning(
                        attempt = 1,
                        statusHeadline = "Look at the camera"
                    ),
                    onStartVipScan = {},
                    onCameraInitialized = {},
                    onCameraInitFailed = {},
                    onFrameAnalyzed = {},
                    onSendCheckOutEmail = {},
                    onResetTerminal = {},
                    onCheckUpdatesClick = { logoClicks.incrementAndGet() }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("app_logo_update_button").assertIsDisplayed()
        composeRule.onNodeWithTag("app_logo_update_button").performClick()
        assertEquals(1, logoClicks.get())
    }
}
