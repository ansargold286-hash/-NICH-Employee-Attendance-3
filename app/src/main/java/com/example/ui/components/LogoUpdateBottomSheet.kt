package com.example.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.R
import com.example.data.update.GitHubSafetyReport
import com.example.data.update.GithubUpdateManager
import com.example.data.update.VersionMetadata
import com.example.security.EnforceWindowSecureFlag
import com.example.ui.theme.NeonAmber
import com.example.ui.theme.NeonCyan
import com.example.ui.theme.NeonGreen
import com.example.ui.theme.NeonRed
import com.example.ui.theme.ObsidianElevated
import com.example.ui.theme.ObsidianOutline
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.io.File

sealed interface LogoUpdateSheetState {
    data object Hidden : LogoUpdateSheetState

    data class Checking(
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState

    data class UpdateAvailable(
        val metadata: VersionMetadata,
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState

    data class Downloading(
        val metadata: VersionMetadata,
        val progressPercent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState

    data class NeedsUninstallOldApp(
        val metadata: VersionMetadata,
        val apkFile: File,
        val safetyReport: GitHubSafetyReport,
        val uninstallCancelled: Boolean = false,
        val statusMessage: String? = null
    ) : LogoUpdateSheetState

    data class NeedsInstallPermission(
        val metadata: VersionMetadata,
        val apkFile: File,
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState

    data class ReadyToInstall(
        val metadata: VersionMetadata,
        val apkFile: File,
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState

    data class UpToDate(
        val remoteMetadata: VersionMetadata?,
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState

    data class Error(
        val metadata: VersionMetadata?,
        val message: String,
        val safetyReport: GitHubSafetyReport
    ) : LogoUpdateSheetState
}

@Composable
fun LogoUpdateBottomSheet(
    state: LogoUpdateSheetState,
    onStartUpdateDownload: (VersionMetadata) -> Unit,
    onRequestInstallPermission: () -> Unit,
    onInstallDownloadedApk: (File) -> Unit,
    onRecheckUpdates: () -> Unit,
    onOpenStoreLink: () -> Unit,
    onDismiss: () -> Unit,
    onUninstallOldApp: (VersionMetadata, File) -> Unit = { _, _ -> },
    onRecheckUninstallStatus: (VersionMetadata, File) -> Unit = { _, _ -> }
) {
    if (state is LogoUpdateSheetState.Hidden) return

    EnforceWindowSecureFlag()
    val isDownloading = state is LogoUpdateSheetState.Downloading
    BackHandler(enabled = !isDownloading) {
        onDismiss()
    }

    val safetyReport = when (state) {
        LogoUpdateSheetState.Hidden -> return
        is LogoUpdateSheetState.Checking -> state.safetyReport
        is LogoUpdateSheetState.UpdateAvailable -> state.safetyReport
        is LogoUpdateSheetState.Downloading -> state.safetyReport
        is LogoUpdateSheetState.NeedsUninstallOldApp -> state.safetyReport
        is LogoUpdateSheetState.NeedsInstallPermission -> state.safetyReport
        is LogoUpdateSheetState.ReadyToInstall -> state.safetyReport
        is LogoUpdateSheetState.UpToDate -> state.safetyReport
        is LogoUpdateSheetState.Error -> state.safetyReport
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianVoid.copy(alpha = 0.68f))
            .pointerInput(isDownloading) {
                detectTapGestures {
                    if (!isDownloading) onDismiss()
                }
            },
        contentAlignment = Alignment.BottomCenter
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
            color = ObsidianSurface,
            tonalElevation = 12.dp,
            border = BorderStroke(1.5.dp, NeonCyan.copy(alpha = 0.5f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .pointerInput(Unit) {
                    detectTapGestures { /* Consume taps inside the sheet */ }
                }
                .testTag("logo_update_bottom_sheet")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header with App Logo, App Name & Publisher
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        NichOfficialLogoBadge(
                            size = 46.dp,
                            cornerRadius = 12.dp
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleMedium,
                                color = TextPrimary,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE}) • ${stringResource(R.string.logo_update_sheet_publisher)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = NeonCyan,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (!isDownloading) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("logo_close_sheet_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.logo_update_close),
                                tint = TextSecondary
                            )
                        }
                    }
                }

                // Scrollable middle details section
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GitHubSafetyStatusCard(report = safetyReport)

                    when (state) {
                        is LogoUpdateSheetState.Checking -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ObsidianElevated,
                                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.45f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(
                                        color = NeonCyan,
                                        strokeWidth = 2.5.dp,
                                        modifier = Modifier.size(22.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.logo_update_checking),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextPrimary
                                    )
                                }
                            }
                        }

                        is LogoUpdateSheetState.UpdateAvailable -> {
                            UpdateReleaseCard(metadata = state.metadata)
                        }

                        is LogoUpdateSheetState.Downloading -> {
                            val sizeLabel = formatProgressBytes(state.downloadedBytes, state.totalBytes)
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = ObsidianElevated,
                                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Downloading v${state.metadata.latestVersionName} (Build ${state.metadata.latestVersionCode})…",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = NeonCyan,
                                        fontWeight = FontWeight.Bold
                                    )
                                    if (state.totalBytes > 0L) {
                                        LinearProgressIndicator(
                                            progress = { (state.progressPercent / 100f).coerceIn(0f, 1f) },
                                            color = NeonGreen,
                                            trackColor = ObsidianVoid,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("logo_update_progress")
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            color = NeonGreen,
                                            trackColor = ObsidianVoid,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("logo_update_progress")
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = stringResource(R.string.downloading_update),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary
                                        )
                                        Text(
                                            text = if (state.totalBytes > 0L) {
                                                "${state.progressPercent}% ($sizeLabel)"
                                            } else {
                                                sizeLabel
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = NeonGreen,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        is LogoUpdateSheetState.NeedsUninstallOldApp -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = NeonAmber.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, NeonAmber.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("logo_uninstall_old_app_card")
                            ) {
                                Text(
                                    text = state.statusMessage
                                        ?: stringResource(R.string.uninstall_old_app_required_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NeonAmber,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        is LogoUpdateSheetState.NeedsInstallPermission -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = NeonAmber.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, NeonAmber.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.install_permission_required_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NeonAmber,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        is LogoUpdateSheetState.ReadyToInstall -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = NeonGreen.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.55f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = stringResource(R.string.update_ready_to_install_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = NeonGreen,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }

                        is LogoUpdateSheetState.UpToDate -> {
                            CurrentAndPreviousDetailsCard(remoteMetadata = state.remoteMetadata)
                        }

                        is LogoUpdateSheetState.Error -> {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = NeonRed.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, NeonRed.copy(alpha = 0.55f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("logo_update_error_card")
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.logo_update_error_title),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = NeonRed,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = state.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextPrimary
                                    )
                                }
                            }
                            CurrentAndPreviousDetailsCard(remoteMetadata = state.metadata)
                        }

                        LogoUpdateSheetState.Hidden -> Unit
                    }
                }

                // Bottom-anchored primary action area
                when (state) {
                    is LogoUpdateSheetState.UpdateAvailable -> {
                        Button(
                            onClick = { onStartUpdateDownload(state.metadata) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NeonGreen,
                                contentColor = ObsidianVoid
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("logo_update_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Download,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.mandatory_update_cta),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    is LogoUpdateSheetState.Downloading -> {
                        Button(
                            onClick = {},
                            enabled = false,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                        ) {
                            Text(
                                text = "Downloading ${state.progressPercent}%…",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    is LogoUpdateSheetState.NeedsUninstallOldApp -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    onRecheckUninstallStatus(state.metadata, state.apkFile)
                                },
                                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.6f)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("logo_recheck_uninstall_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.recheck_uninstall_status_button),
                                    color = NeonCyan,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { onUninstallOldApp(state.metadata, state.apkFile) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NeonAmber,
                                    contentColor = ObsidianVoid
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("logo_uninstall_old_app_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.uninstall_old_app_button),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    is LogoUpdateSheetState.NeedsInstallPermission -> {
                        Button(
                            onClick = onRequestInstallPermission,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NeonAmber,
                                contentColor = ObsidianVoid
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("logo_grant_install_permission_button")
                        ) {
                            Text(
                                text = stringResource(R.string.allow_app_installs_button),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    is LogoUpdateSheetState.ReadyToInstall -> {
                        Button(
                            onClick = { onInstallDownloadedApk(state.apkFile) },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NeonCyan,
                                contentColor = ObsidianVoid
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .minimumInteractiveComponentSize()
                                .testTag("logo_install_apk_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.InstallMobile,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.install_update_now_button),
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    is LogoUpdateSheetState.UpToDate -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenStoreLink,
                                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.6f)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("logo_open_store_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                    contentDescription = null,
                                    tint = NeonCyan,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.logo_update_open_store),
                                    color = NeonCyan,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = onRecheckUpdates,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NeonCyan,
                                    contentColor = ObsidianVoid
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("logo_recheck_updates_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.logo_update_recheck),
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    is LogoUpdateSheetState.Error -> {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenStoreLink,
                                border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.6f)),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("logo_open_store_button")
                            ) {
                                Text(
                                    text = stringResource(R.string.logo_update_open_store),
                                    color = NeonCyan,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            val retryMeta = state.metadata
                            Button(
                                onClick = {
                                    if (retryMeta != null) {
                                        onStartUpdateDownload(retryMeta)
                                    } else {
                                        onRecheckUpdates()
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NeonGreen,
                                    contentColor = ObsidianVoid
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .minimumInteractiveComponentSize()
                                    .testTag("logo_retry_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.retry_button_label),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    is LogoUpdateSheetState.Checking,
                    LogoUpdateSheetState.Hidden -> Unit
                }
            }
        }
    }
}

@Composable
private fun UpdateReleaseCard(metadata: VersionMetadata) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianElevated,
        border = BorderStroke(1.dp, NeonGreen.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("logo_update_available_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SystemUpdate,
                    contentDescription = null,
                    tint = NeonGreen,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "${stringResource(R.string.logo_update_available_badge)} • v${metadata.latestVersionName} (Build ${metadata.latestVersionCode})",
                    style = MaterialTheme.typography.labelLarge,
                    color = NeonGreen,
                    fontWeight = FontWeight.Bold
                )
            }
            Text(
                text = stringResource(R.string.app_update_available_title),
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary,
                fontWeight = FontWeight.Medium
            )
            if (metadata.releaseNotes.isNotBlank()) {
                Text(
                    text = metadata.releaseNotes,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            }
            Text(
                text = stringResource(R.string.app_update_keeps_data_note),
                style = MaterialTheme.typography.labelSmall,
                color = NeonCyan
            )
        }
    }
}

@Composable
private fun CurrentAndPreviousDetailsCard(remoteMetadata: VersionMetadata?) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = ObsidianElevated,
        border = BorderStroke(1.dp, ObsidianOutline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("logo_up_to_date_details")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = NeonGreen,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = stringResource(R.string.logo_update_up_to_date_badge),
                    style = MaterialTheme.typography.labelLarge,
                    color = NeonGreen,
                    fontWeight = FontWeight.Bold
                )
            }

            if (remoteMetadata != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = NeonCyan.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, NeonCyan.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        Text(
                            text = "GitHub Release Synced: v${remoteMetadata.latestVersionName} (Build ${remoteMetadata.latestVersionCode})",
                            style = MaterialTheme.typography.labelMedium,
                            color = NeonCyan,
                            fontWeight = FontWeight.Bold
                        )
                        if (remoteMetadata.releaseNotes.isNotBlank()) {
                            Text(
                                text = remoteMetadata.releaseNotes,
                                style = MaterialTheme.typography.bodySmall,
                                color = TextPrimary
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.History,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = stringResource(R.string.logo_update_details_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                )
            }

            GithubUpdateManager.RELEASE_HISTORY.forEach { entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(ObsidianSurface.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (entry.versionCode == BuildConfig.VERSION_CODE) NeonGreen else NeonCyan,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = entry.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Package: ${BuildConfig.APPLICATION_ID} • Store: ${GithubUpdateManager.AS_PLUS_STORE_URL}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
