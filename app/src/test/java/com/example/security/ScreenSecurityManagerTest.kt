package com.example.security

import android.app.Activity
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.example.MainActivity
import com.example.NichAttendanceApplication
import com.example.data.update.GitHubSafetyReport
import com.example.data.update.GitHubSafetySeverity
import com.example.data.update.VersionMetadata
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.AppUpdateUiState
import com.example.ui.components.LogoUpdateBottomSheet
import com.example.ui.components.LogoUpdateSheetState
import com.example.ui.components.MandatoryReinstallDialog
import com.example.ui.screens.EmployeeRegistrationScreen
import com.example.ui.screens.TerminalDashboardScreen
import com.example.ui.theme.NichAttendanceTheme
import com.example.ui.viewmodel.TerminalUiPhase
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xxhdpi")
class ScreenSecurityManagerTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun applicationAndMainActivity_keepFlagSecureClearedSoScreenshotsWork() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(app is NichAttendanceApplication)

        val controller = Robolectric.buildActivity(MainActivity::class.java)
            .create()
            .start()
            .resume()
        val activity = controller.get()
        assertFalse(
            "MainActivity window must NOT have FLAG_SECURE set",
            ScreenSecurityManager.isSecureFlagApplied(activity.window)
        )
        assertTrue(
            (activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) == 0
        )

        // Even if FLAG_SECURE were added externally, clearSecureFlag removes it cleanly
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        assertTrue(ScreenSecurityManager.isSecureFlagApplied(activity.window))
        ScreenSecurityManager.clearSecureFlag(activity)
        assertFalse(ScreenSecurityManager.isSecureFlagApplied(activity.window))

        // Secondary activity created inside NichAttendanceApplication must also allow screenshots
        val secondaryController = Robolectric.buildActivity(ComponentActivity::class.java)
            .create()
            .start()
            .resume()
        val secondary: Activity = secondaryController.get()
        assertFalse(
            "All activities under NichAttendanceApplication must allow screenshots",
            ScreenSecurityManager.isSecureFlagApplied(secondary.window)
        )
    }

    @Test
    fun terminalDashboardScreen_allowsScreenshotsWithoutBlocking() {
        composeRule.setContent {
            NichAttendanceTheme {
                TerminalDashboardScreen(
                    terminalPhase = TerminalUiPhase.Scanning(
                        attempt = 1,
                        statusHeadline = "Align face inside center frame"
                    ),
                    onStartVipScan = {},
                    onCameraInitialized = {},
                    onCameraInitFailed = {},
                    onFrameAnalyzed = {},
                    onSendCheckOutEmail = {},
                    onResetTerminal = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertFalse(ScreenSecurityManager.isSecureFlagApplied(composeRule.activity.window))
        composeRule.onNodeWithTag("app_logo_update_button").assertIsDisplayed()
    }

    @Test
    fun employeeRegistrationScreen_allowsScreenshotsWithoutBlocking() {
        composeRule.setContent {
            NichAttendanceTheme {
                EmployeeRegistrationScreen(
                    savedEmployees = emptyList(),
                    onRegisterBatch = {},
                    onDeleteEmployee = {},
                    onNavigateToScanner = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertFalse(ScreenSecurityManager.isSecureFlagApplied(composeRule.activity.window))
        composeRule.onNodeWithTag("registration_app_logo_button").assertIsDisplayed()
    }

    @Test
    fun updateDialogsAndLogoSheet_allowScreenshotsAndRenderCleanly() {
        val safety = GitHubSafetyReport(
            severity = GitHubSafetySeverity.VERIFIED,
            headline = "Verified"
        )
        val meta = VersionMetadata(
            latestVersionCode = 12,
            latestVersionName = "2.1.0",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk",
            packageId = "com.aistudio.nichattendance.bndjkp"
        )

        composeRule.setContent {
            NichAttendanceTheme {
                LogoUpdateBottomSheet(
                    state = LogoUpdateSheetState.UpdateAvailable(meta, safety),
                    onStartUpdateDownload = {},
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = {},
                    onRecheckUpdates = {},
                    onOpenStoreLink = {},
                    onDismiss = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertFalse(ScreenSecurityManager.isSecureFlagApplied(composeRule.activity.window))
        composeRule.onNodeWithTag("logo_update_bottom_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("logo_update_button").assertIsDisplayed()
    }

    @Test
    fun alertDialogs_keepScreenshotsAllowedOnDialogAndHostWindows() {
        val safety = GitHubSafetyReport(
            severity = GitHubSafetySeverity.VERIFIED,
            headline = "Verified"
        )
        val meta = VersionMetadata(
            latestVersionCode = 12,
            latestVersionName = "2.1.0",
            apkUrl = "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/NICH-Attendance-3-v2.1.0-debug.apk",
            packageId = "com.aistudio.nichattendance.bndjkp"
        )

        composeRule.setContent {
            NichAttendanceTheme {
                AppUpdateDialog(
                    state = AppUpdateUiState.Available(meta),
                    onDownloadUpdate = {},
                    onRequestInstallPermission = {},
                    onInstallDownloadedApk = {},
                    onDismiss = {},
                    safetyReport = safety
                )
                MandatoryReinstallDialog(
                    visible = false,
                    daysElapsedSinceInstall = 0,
                    onOpenStoreUpdate = {}
                )
            }
        }
        composeRule.waitForIdle()

        assertFalse(ScreenSecurityManager.isSecureFlagApplied(composeRule.activity.window))
        composeRule.onNodeWithTag("app_update_dialog").assertIsDisplayed()
    }
}
