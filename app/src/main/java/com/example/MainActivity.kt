package com.example

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.local.OfflineAttendanceStore
import com.example.data.location.AndroidLocationAddressProvider
import com.example.data.remote.ServerSyncClient
import com.example.data.report.AttendanceEmailReporter
import com.example.data.repository.AttendanceRepository
import com.example.data.time.SntpNetworkTimeProvider
import com.example.data.update.GitHubSafetyReport
import com.example.data.update.GithubUpdateManager
import com.example.data.update.MandatoryUpdateCycleManager
import com.example.data.update.VersionMetadata
import com.example.security.ScreenSecurityManager
import com.example.ui.components.AppUpdateDialog
import com.example.ui.components.AppUpdateUiState
import com.example.ui.components.LogoUpdateBottomSheet
import com.example.ui.components.LogoUpdateSheetState
import com.example.ui.components.MandatoryReinstallDialog
import com.example.ui.screens.EmployeeRegistrationScreen
import com.example.ui.screens.StartupPermissionGateScreen
import com.example.ui.screens.TerminalDashboardScreen
import com.example.ui.screens.openAppSystemSettings
import com.example.ui.screens.readStartupPermissionStatus
import com.example.ui.theme.NichAttendanceTheme
import com.example.ui.theme.ObsidianVoid
import com.example.ui.viewmodel.AttendanceViewModel
import com.example.ui.viewmodel.DataUiState
import com.example.voice.AndroidVoiceAssistant
import com.example.voice.VoicePromptScript
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScreenSecurityManager.clearSecureFlag(this)
        enableEdgeToEdge()
        setContent {
            NichAttendanceTheme {
                AppNavigation()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ScreenSecurityManager.clearSecureFlag(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        ScreenSecurityManager.clearSecureFlag(this)
    }
}

private fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

@Composable
fun AppNavigation() {
    val context = LocalContext.current
    var permissionStatus by remember {
        mutableStateOf(readStartupPermissionStatus(context))
    }

    if (!permissionStatus.allGranted) {
        val gateVoiceAssistant = remember(context) { AndroidVoiceAssistant(context) }
        DisposableEffect(gateVoiceAssistant) {
            onDispose { gateVoiceAssistant.shutdown() }
        }
        StartupPermissionGateScreen(
            status = permissionStatus,
            onRefreshPermissions = {
                permissionStatus = readStartupPermissionStatus(context)
            },
            onSpeakPermissionWarning = {
                gateVoiceAssistant.speak(
                    VoicePromptScript.REQUIRED_PERMISSIONS_WARNING_PROMPT,
                    flush = true
                )
            },
            onOpenSystemSettings = {
                openAppSystemSettings(context)
            }
        )
        return
    }

    val firebaseAuth: FirebaseAuth? = remember(context) {
        val ready = FirebaseApp.getApps(context).isNotEmpty() || FirebaseApp.initializeApp(context) != null
        if (ready) Firebase.auth else null
    }

    if (firebaseAuth != null) {
        val currentUser by firebaseAuth.authStateFlow()
            .collectAsStateWithLifecycle(initialValue = firebaseAuth.currentUser)
        val user = currentUser

        key(user?.uid ?: "offline") {
            StrictBiometricTerminalShell(currentUserId = user?.uid)
        }
    } else {
        key("offline_no_firebase") {
            StrictBiometricTerminalShell(currentUserId = null)
        }
    }
}

@Composable
private fun StrictBiometricTerminalShell(
    currentUserId: String?
) {
    val viewModel: AttendanceViewModel = viewModel(
        key = currentUserId ?: "offline",
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val offlineStore = OfflineAttendanceStore(app)
                val emailReporter = AttendanceEmailReporter(app)
                val cloudRepository = if (!currentUserId.isNullOrBlank()) {
                    val databaseId = app.getString(R.string.firestore_database_id)
                    val db = FirebaseFirestore.getInstance(databaseId)
                    AttendanceRepository(db)
                } else {
                    null
                }
                val voiceAssistant = AndroidVoiceAssistant(app)
                val networkTimeProvider = SntpNetworkTimeProvider()
                val locationProvider = AndroidLocationAddressProvider(app)
                val serverSyncClient = ServerSyncClient()
                AttendanceViewModel(
                    offlineStore = offlineStore,
                    repository = cloudRepository,
                    currentUserId = currentUserId,
                    emailReporter = emailReporter,
                    voiceSpeaker = voiceAssistant,
                    networkTimeProvider = networkTimeProvider,
                    locationProvider = locationProvider,
                    serverSyncClient = serverSyncClient
                )
            }
        }
    )

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val terminalPhase by viewModel.terminalPhase.collectAsStateWithLifecycle()
    val showRegistration by viewModel.showRegistrationScreen.collectAsStateWithLifecycle()
    val networkTimeStatus by viewModel.networkTimeStatus.collectAsStateWithLifecycle()
    val employeesUi by viewModel.employeesState.collectAsStateWithLifecycle()
    val employeesList = (employeesUi as? DataUiState.Success)?.data.orEmpty()

    val updateManager = remember(context) { GithubUpdateManager(context) }
    val updateCycleManager = remember(context) { MandatoryUpdateCycleManager(context) }
    var updateUiState by remember { mutableStateOf<AppUpdateUiState>(AppUpdateUiState.Hidden) }
    var logoUpdateSheetState by remember { mutableStateOf<LogoUpdateSheetState>(LogoUpdateSheetState.Hidden) }
    var pendingUninstallTarget by remember {
        mutableStateOf<Triple<Boolean, VersionMetadata, java.io.File>?>(null)
    }
    var logoOperationJob by remember { mutableStateOf<Job?>(null) }
    var dialogDownloadJob by remember { mutableStateOf<Job?>(null) }
    var safetyReport by remember(updateManager) {
        mutableStateOf<GitHubSafetyReport?>(updateManager.validateStaticSafetyConfig())
    }
    var cycleEvaluation by remember(updateCycleManager) {
        mutableStateOf(updateCycleManager.evaluateAndSyncCycle())
    }
    var lastSuccessfulGithubCheckMs by remember { mutableStateOf(0L) }
    var dismissedUpdateKey by remember { mutableStateOf<String?>(null) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && cycleEvaluation.isMandatoryReinstallDue) {
            updateCycleManager.showMandatoryUpdateNotification(forceRepost = true)
        }
    }

    fun evaluatePostUninstallState(
        metadata: VersionMetadata,
        apkFile: java.io.File,
        fromLogoSheet: Boolean,
        warnIfStillInstalled: Boolean
    ) {
        val currentSafety = safetyReport ?: updateManager.validateStaticSafetyConfig()
        val expectedPkg = metadata.packageId.trim().takeIf { it.isNotEmpty() }
        val integrityIssue = updateManager.verifyApkIntegrity(apkFile, expectedPkg)
        if (integrityIssue != null) {
            if (fromLogoSheet) {
                logoUpdateSheetState = LogoUpdateSheetState.Error(
                    metadata = metadata,
                    message = integrityIssue,
                    safetyReport = currentSafety
                )
            } else {
                updateUiState = AppUpdateUiState.Error(metadata, integrityIssue)
            }
            return
        }

        if (!updateManager.isExistingPackageInstalled(expectedPkg)) {
            if (updateManager.canInstallPackages()) {
                if (fromLogoSheet) {
                    logoUpdateSheetState = LogoUpdateSheetState.ReadyToInstall(
                        metadata = metadata,
                        apkFile = apkFile,
                        safetyReport = currentSafety
                    )
                } else {
                    updateUiState = AppUpdateUiState.ReadyToInstall(metadata, apkFile)
                }
            } else {
                if (fromLogoSheet) {
                    logoUpdateSheetState = LogoUpdateSheetState.NeedsInstallPermission(
                        metadata = metadata,
                        apkFile = apkFile,
                        safetyReport = currentSafety
                    )
                } else {
                    updateUiState = AppUpdateUiState.NeedsInstallPermission(metadata, apkFile)
                }
            }
        } else {
            val cancelMsg = if (warnIfStillInstalled) {
                context.getString(R.string.uninstall_cancelled_retry_note)
            } else {
                null
            }
            if (fromLogoSheet) {
                logoUpdateSheetState = LogoUpdateSheetState.NeedsUninstallOldApp(
                    metadata = metadata,
                    apkFile = apkFile,
                    safetyReport = currentSafety,
                    uninstallCancelled = warnIfStillInstalled,
                    statusMessage = cancelMsg
                )
            } else {
                updateUiState = AppUpdateUiState.NeedsUninstallOldApp(
                    metadata = metadata,
                    apkFile = apkFile,
                    uninstallCancelled = warnIfStillInstalled,
                    statusMessage = cancelMsg
                )
            }
        }
    }

    val uninstallOldAppLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val target = pendingUninstallTarget
        pendingUninstallTarget = null
        if (target != null) {
            evaluatePostUninstallState(
                metadata = target.second,
                apkFile = target.third,
                fromLogoSheet = target.first,
                warnIfStillInstalled = true
            )
            return@rememberLauncherForActivityResult
        }
        val currentLogo = logoUpdateSheetState
        if (currentLogo is LogoUpdateSheetState.NeedsUninstallOldApp) {
            evaluatePostUninstallState(
                metadata = currentLogo.metadata,
                apkFile = currentLogo.apkFile,
                fromLogoSheet = true,
                warnIfStillInstalled = true
            )
        }
        val currentDialog = updateUiState
        if (currentDialog is AppUpdateUiState.NeedsUninstallOldApp) {
            evaluatePostUninstallState(
                metadata = currentDialog.metadata,
                apkFile = currentDialog.apkFile,
                fromLogoSheet = false,
                warnIfStillInstalled = true
            )
        }
    }

    fun launchUninstallOldAppFlow(
        metadata: VersionMetadata,
        apkFile: java.io.File,
        fromLogoSheet: Boolean
    ) {
        val currentSafety = safetyReport ?: updateManager.validateStaticSafetyConfig()
        pendingUninstallTarget = Triple(fromLogoSheet, metadata, apkFile)
        val targetPkg = metadata.packageId.trim().takeIf { it.isNotEmpty() }
        runCatching {
            uninstallOldAppLauncher.launch(
                updateManager.buildUninstallOldAppIntent(
                    forActivityResult = true,
                    packageNameOverride = targetPkg
                )
            )
        }.onFailure { err ->
            pendingUninstallTarget = null
            val msg = err.localizedMessage ?: context.getString(R.string.uninstall_launch_failed_note)
            if (fromLogoSheet) {
                logoUpdateSheetState = LogoUpdateSheetState.Error(
                    metadata = metadata,
                    message = msg,
                    safetyReport = currentSafety
                )
            } else {
                updateUiState = AppUpdateUiState.Error(metadata, msg)
            }
        }
    }

    fun launchApkInstaller(apkFile: java.io.File, metadata: VersionMetadata? = null, fromLogoSheet: Boolean = false) {
        val expectedPkg = metadata?.packageId?.trim()?.takeIf { it.isNotEmpty() }
        val compatIssue = updateManager.verifyApkCompatibility(apkFile, expectedPkg)
        if (compatIssue != null) {
            if (fromLogoSheet) {
                logoUpdateSheetState = LogoUpdateSheetState.Error(
                    metadata = metadata,
                    message = compatIssue,
                    safetyReport = safetyReport ?: updateManager.validateStaticSafetyConfig()
                )
            } else if (metadata != null) {
                updateUiState = AppUpdateUiState.Error(metadata, compatIssue)
            }
            return
        }
        runCatching {
            context.startActivity(updateManager.buildInstallApkIntent(apkFile))
        }.onFailure { err ->
            val msg = err.localizedMessage ?: "Unable to open Android Package Installer."
            if (fromLogoSheet) {
                logoUpdateSheetState = LogoUpdateSheetState.Error(
                    metadata = metadata,
                    message = msg,
                    safetyReport = safetyReport ?: updateManager.validateStaticSafetyConfig()
                )
            } else if (metadata != null) {
                updateUiState = AppUpdateUiState.Error(metadata, msg)
            }
        }
    }

    fun openLogoUpdateCheckSheet() {
        logoOperationJob?.cancel()
        val initialSafety = safetyReport ?: updateManager.validateStaticSafetyConfig()
        logoUpdateSheetState = LogoUpdateSheetState.Checking(initialSafety)
        logoOperationJob = coroutineScope.launch {
            val outcome = updateManager.checkForUpdateWithSafety()
            safetyReport = outcome.safetyReport
            logoUpdateSheetState = when {
                outcome.availableUpdate != null -> LogoUpdateSheetState.UpdateAvailable(
                    metadata = outcome.availableUpdate,
                    safetyReport = outcome.safetyReport
                )
                !outcome.checkErrorMessage.isNullOrBlank() -> LogoUpdateSheetState.Error(
                    metadata = null,
                    message = outcome.checkErrorMessage,
                    safetyReport = outcome.safetyReport
                )
                else -> LogoUpdateSheetState.UpToDate(
                    remoteMetadata = outcome.remoteMetadata,
                    safetyReport = outcome.safetyReport
                )
            }
        }
    }

    fun startUpdateDownload(metadata: VersionMetadata) {
        dialogDownloadJob?.cancel()
        dialogDownloadJob = coroutineScope.launch {
            updateUiState = AppUpdateUiState.Downloading(
                metadata = metadata,
                progressPercent = 0,
                downloadedBytes = 0L,
                totalBytes = -1L
            )
            val result = updateManager.downloadApk(
                apkUrl = metadata.apkUrl,
                versionName = metadata.latestVersionName,
                expectedPackageOverride = metadata.packageId.trim().takeIf { it.isNotEmpty() }
            ) { percent, downloaded, total ->
                updateUiState = AppUpdateUiState.Downloading(
                    metadata = metadata,
                    progressPercent = percent,
                    downloadedBytes = downloaded,
                    totalBytes = total
                )
            }
            result.onSuccess { apkFile ->
                evaluatePostUninstallState(
                    metadata = metadata,
                    apkFile = apkFile,
                    fromLogoSheet = false,
                    warnIfStillInstalled = false
                )
            }.onFailure { err ->
                updateManager.cleanUpIncompleteUpdateFiles()
                updateUiState = AppUpdateUiState.Error(
                    metadata = metadata,
                    message = err.localizedMessage ?: "Failed to download APK update."
                )
            }
        }
    }

    fun startLogoSheetDownload(metadata: VersionMetadata) {
        logoOperationJob?.cancel()
        val currentSafety = safetyReport ?: updateManager.validateStaticSafetyConfig()
        logoOperationJob = coroutineScope.launch {
            logoUpdateSheetState = LogoUpdateSheetState.Downloading(
                metadata = metadata,
                progressPercent = 0,
                downloadedBytes = 0L,
                totalBytes = -1L,
                safetyReport = currentSafety
            )
            val result = updateManager.downloadApk(
                apkUrl = metadata.apkUrl,
                versionName = metadata.latestVersionName,
                expectedPackageOverride = metadata.packageId.trim().takeIf { it.isNotEmpty() }
            ) { percent, downloaded, total ->
                logoUpdateSheetState = LogoUpdateSheetState.Downloading(
                    metadata = metadata,
                    progressPercent = percent,
                    downloadedBytes = downloaded,
                    totalBytes = total,
                    safetyReport = currentSafety
                )
            }
            result.onSuccess { apkFile ->
                evaluatePostUninstallState(
                    metadata = metadata,
                    apkFile = apkFile,
                    fromLogoSheet = true,
                    warnIfStillInstalled = false
                )
            }.onFailure { err ->
                updateManager.cleanUpIncompleteUpdateFiles()
                logoUpdateSheetState = LogoUpdateSheetState.Error(
                    metadata = metadata,
                    message = err.localizedMessage ?: "Failed to download APK update.",
                    safetyReport = currentSafety
                )
            }
        }
    }

    // Request runtime notification permission on Android 13+ so 15-day midnight notifications display cleanly
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    // Clean any incomplete update files, sync 15-day midnight alarm + evaluate GitHub version & release safety silently on launch
    LaunchedEffect(updateManager, updateCycleManager) {
        updateManager.cleanUpIncompleteUpdateFiles()
        val evaluated = updateCycleManager.evaluateAndSyncCycle()
        cycleEvaluation = evaluated
        updateCycleManager.scheduleNextMidnightAlarm()
        if (evaluated.isMandatoryReinstallDue) {
            updateCycleManager.showMandatoryUpdateNotification()
            viewModel.speakMandatoryUpdatePrompt()
        }

        val outcome = updateManager.checkForUpdateWithSafety()
        safetyReport = outcome.safetyReport
        if (outcome.checkErrorMessage == null) {
            lastSuccessfulGithubCheckMs = System.currentTimeMillis()
        }
        val available = outcome.availableUpdate
        val updateKey = available?.let { "${it.latestVersionCode}:${it.latestVersionName}:${it.packageId}" }
        if (!evaluated.isMandatoryReinstallDue && available != null && updateKey != dismissedUpdateKey) {
            updateUiState = AppUpdateUiState.Available(available)
        }
    }

    // Re-check 15-day cycle + resume Unknown App Sources install + active GitHub check on foreground resume
    DisposableEffect(lifecycleOwner, updateUiState, logoUpdateSheetState) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                val evaluated = updateCycleManager.evaluateAndSyncCycle()
                cycleEvaluation = evaluated
                updateCycleManager.scheduleNextMidnightAlarm()
                if (evaluated.isMandatoryReinstallDue) {
                    updateCycleManager.showMandatoryUpdateNotification()
                    viewModel.speakMandatoryUpdatePrompt()
                }
                val current = updateUiState
                val currentTargetPkg = when (current) {
                    is AppUpdateUiState.NeedsUninstallOldApp -> current.metadata.packageId.trim().takeIf { it.isNotEmpty() }
                    is AppUpdateUiState.NeedsInstallPermission -> current.metadata.packageId.trim().takeIf { it.isNotEmpty() }
                    else -> null
                }
                if (current is AppUpdateUiState.NeedsUninstallOldApp &&
                    !updateManager.isExistingPackageInstalled(currentTargetPkg)
                ) {
                    evaluatePostUninstallState(
                        metadata = current.metadata,
                        apkFile = current.apkFile,
                        fromLogoSheet = false,
                        warnIfStillInstalled = false
                    )
                } else if (current is AppUpdateUiState.NeedsInstallPermission &&
                    updateManager.canInstallPackages()
                ) {
                    evaluatePostUninstallState(
                        metadata = current.metadata,
                        apkFile = current.apkFile,
                        fromLogoSheet = false,
                        warnIfStillInstalled = false
                    )
                }
                val currentLogo = logoUpdateSheetState
                val logoTargetPkg = when (currentLogo) {
                    is LogoUpdateSheetState.NeedsUninstallOldApp -> currentLogo.metadata.packageId.trim().takeIf { it.isNotEmpty() }
                    is LogoUpdateSheetState.NeedsInstallPermission -> currentLogo.metadata.packageId.trim().takeIf { it.isNotEmpty() }
                    else -> null
                }
                if (currentLogo is LogoUpdateSheetState.NeedsUninstallOldApp &&
                    !updateManager.isExistingPackageInstalled(logoTargetPkg)
                ) {
                    evaluatePostUninstallState(
                        metadata = currentLogo.metadata,
                        apkFile = currentLogo.apkFile,
                        fromLogoSheet = true,
                        warnIfStillInstalled = false
                    )
                } else if (currentLogo is LogoUpdateSheetState.NeedsInstallPermission &&
                    updateManager.canInstallPackages()
                ) {
                    evaluatePostUninstallState(
                        metadata = currentLogo.metadata,
                        apkFile = currentLogo.apkFile,
                        fromLogoSheet = true,
                        warnIfStillInstalled = false
                    )
                }
                val now = System.currentTimeMillis()
                val shouldRetryOrRefresh = lastSuccessfulGithubCheckMs == 0L ||
                    (now - lastSuccessfulGithubCheckMs >= 60_000L)
                if (!evaluated.isMandatoryReinstallDue &&
                    updateUiState is AppUpdateUiState.Hidden &&
                    logoUpdateSheetState is LogoUpdateSheetState.Hidden &&
                    shouldRetryOrRefresh
                ) {
                    lastSuccessfulGithubCheckMs = now
                    coroutineScope.launch {
                        val outcome = updateManager.checkForUpdateWithSafety()
                        safetyReport = outcome.safetyReport
                        if (outcome.checkErrorMessage != null) {
                            lastSuccessfulGithubCheckMs = 0L
                        } else {
                            lastSuccessfulGithubCheckMs = System.currentTimeMillis()
                        }
                        val available = outcome.availableUpdate
                        val updateKey = available?.let { "${it.latestVersionCode}:${it.latestVersionName}:${it.packageId}" }
                        if (!cycleEvaluation.isMandatoryReinstallDue &&
                            available != null &&
                            updateKey != dismissedUpdateKey &&
                            updateUiState is AppUpdateUiState.Hidden
                        ) {
                            updateUiState = AppUpdateUiState.Available(available)
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid),
        containerColor = ObsidianVoid,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (showRegistration) {
                EmployeeRegistrationScreen(
                    savedEmployees = employeesList,
                    onRegisterBatch = viewModel::registerEmployeesBatch,
                    onDeleteEmployee = viewModel::deleteRegisteredEmployee,
                    onNavigateToScanner = viewModel::closeRegistrationScreen,
                    onAppLogoClick = { openLogoUpdateCheckSheet() }
                )
            } else {
                TerminalDashboardScreen(
                    terminalPhase = terminalPhase,
                    onStartVipScan = viewModel::startVipBiometricScan,
                    onCameraInitialized = viewModel::onCameraInitialized,
                    onCameraInitFailed = viewModel::onCameraInitFailed,
                    onFrameAnalyzed = viewModel::onLiveFaceFrameAnalyzed,
                    onSendCheckOutEmail = {
                        viewModel.sendEmailAndFinish { intent ->
                            runCatching { context.startActivity(intent) }
                        }
                    },
                    onResetTerminal = viewModel::resetToReady,
                    onAttemptSkipCheckOutEmail = viewModel::attemptSkipOrDismissCheckOut,
                    networkTimeLabel = networkTimeStatus.sourceLabel,
                    onCnicFrameAnalyzed = viewModel::onCnicFrameAnalyzed,
                    onCancelCnicScan = viewModel::cancelCnicStepToFaceScan,
                    onCheckUpdatesClick = { openLogoUpdateCheckSheet() }
                )
            }
        }
    }

    if (cycleEvaluation.isMandatoryReinstallDue) {
        MandatoryReinstallDialog(
            visible = true,
            daysElapsedSinceInstall = cycleEvaluation.daysElapsedSinceInstall,
            safetyReport = safetyReport,
            onOpenStoreUpdate = {
                runCatching {
                    context.startActivity(updateCycleManager.buildStoreUpdateIntent())
                }
            }
        )
    } else if (logoUpdateSheetState !is LogoUpdateSheetState.Hidden) {
        LogoUpdateBottomSheet(
            state = logoUpdateSheetState,
            onStartUpdateDownload = { metadata -> startLogoSheetDownload(metadata) },
            onRequestInstallPermission = {
                runCatching {
                    context.startActivity(updateManager.buildUnknownAppSourcesIntent())
                }
            },
            onInstallDownloadedApk = { apkFile ->
                val ready = logoUpdateSheetState as? LogoUpdateSheetState.ReadyToInstall
                val readyTargetPkg = ready?.metadata?.packageId?.trim()?.takeIf { it.isNotEmpty() }
                if (updateManager.isExistingPackageInstalled(readyTargetPkg) && ready != null) {
                    evaluatePostUninstallState(
                        metadata = ready.metadata,
                        apkFile = apkFile,
                        fromLogoSheet = true,
                        warnIfStillInstalled = false
                    )
                } else if (updateManager.canInstallPackages()) {
                    launchApkInstaller(apkFile, ready?.metadata, fromLogoSheet = true)
                } else if (ready != null) {
                    logoUpdateSheetState = LogoUpdateSheetState.NeedsInstallPermission(
                        metadata = ready.metadata,
                        apkFile = apkFile,
                        safetyReport = ready.safetyReport
                    )
                }
            },
            onRecheckUpdates = { openLogoUpdateCheckSheet() },
            onOpenStoreLink = {
                runCatching {
                    context.startActivity(updateManager.buildStoreUpdateIntent())
                }
            },
            onDismiss = { logoUpdateSheetState = LogoUpdateSheetState.Hidden },
            onUninstallOldApp = { metadata, apkFile ->
                launchUninstallOldAppFlow(metadata, apkFile, fromLogoSheet = true)
            },
            onRecheckUninstallStatus = { metadata, apkFile ->
                evaluatePostUninstallState(
                    metadata = metadata,
                    apkFile = apkFile,
                    fromLogoSheet = true,
                    warnIfStillInstalled = true
                )
            }
        )
    } else {
        AppUpdateDialog(
            state = updateUiState,
            safetyReport = safetyReport,
            onDownloadUpdate = { metadata -> startUpdateDownload(metadata) },
            onRequestInstallPermission = {
                runCatching {
                    context.startActivity(updateManager.buildUnknownAppSourcesIntent())
                }
            },
            onInstallDownloadedApk = { apkFile ->
                val ready = updateUiState as? AppUpdateUiState.ReadyToInstall
                val readyTargetPkg = ready?.metadata?.packageId?.trim()?.takeIf { it.isNotEmpty() }
                if (updateManager.isExistingPackageInstalled(readyTargetPkg) && ready != null) {
                    evaluatePostUninstallState(
                        metadata = ready.metadata,
                        apkFile = apkFile,
                        fromLogoSheet = false,
                        warnIfStillInstalled = false
                    )
                } else if (updateManager.canInstallPackages()) {
                    launchApkInstaller(apkFile, ready?.metadata, fromLogoSheet = false)
                } else if (ready != null) {
                    updateUiState = AppUpdateUiState.NeedsInstallPermission(ready.metadata, apkFile)
                }
            },
            onDismiss = {
                val activeMeta = when (val s = updateUiState) {
                    is AppUpdateUiState.Available -> s.metadata
                    is AppUpdateUiState.NeedsUninstallOldApp -> s.metadata
                    is AppUpdateUiState.NeedsInstallPermission -> s.metadata
                    is AppUpdateUiState.ReadyToInstall -> s.metadata
                    is AppUpdateUiState.Error -> s.metadata
                    else -> null
                }
                if (activeMeta != null) {
                    dismissedUpdateKey = "${activeMeta.latestVersionCode}:${activeMeta.latestVersionName}:${activeMeta.packageId}"
                }
                updateUiState = AppUpdateUiState.Hidden
            },
            onUninstallOldApp = { metadata, apkFile ->
                launchUninstallOldAppFlow(metadata, apkFile, fromLogoSheet = false)
            },
            onRecheckUninstallStatus = { metadata, apkFile ->
                evaluatePostUninstallState(
                    metadata = metadata,
                    apkFile = apkFile,
                    fromLogoSheet = false,
                    warnIfStillInstalled = true
                )
            }
        )
    }
}
