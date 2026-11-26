package com.example.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class VersionMetadata(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val apkUrl: String,
    val releaseNotes: String = ""
)

enum class GitHubSafetySeverity {
    VERIFIED,
    WARNING,
    ERROR
}

data class GitHubSafetyReport(
    val severity: GitHubSafetySeverity,
    val headline: String,
    val warnings: List<String> = emptyList(),
    val isVersionJsonUrlValid: Boolean = true,
    val isStoreUrlValid: Boolean = true,
    val isReleaseSynced: Boolean = true,
    val remoteVersionCode: Int? = null,
    val remoteVersionName: String? = null,
    val checkedAtMillis: Long = System.currentTimeMillis()
) {
    val hasIssues: Boolean
        get() = severity != GitHubSafetySeverity.VERIFIED || warnings.isNotEmpty()
}

data class GithubCheckOutcome(
    val availableUpdate: VersionMetadata?,
    val safetyReport: GitHubSafetyReport
)

object VersionUpdateParser {

    fun isConfiguredVersionJsonUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (url.isEmpty()) return false
        val validScheme = url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)
        if (!validScheme) return false
        return !url.contains("OWNER/REPO", ignoreCase = true) &&
            !url.contains("YOUR_", ignoreCase = true) &&
            !url.contains("localhost", ignoreCase = true)
    }

    fun isValidAsPlusStoreUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true)) return false
        return url.contains("asplusstorepk-cloud.github.io/as-plus-store", ignoreCase = true)
    }

    fun isValidGitHubApkUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true)) return false
        if (url.contains("OWNER/REPO", ignoreCase = true) || url.contains("YOUR_", ignoreCase = true)) {
            return false
        }
        return url.endsWith(".apk", ignoreCase = true) ||
            url.contains("/releases/download/", ignoreCase = true)
    }

    fun parseVersionJson(rawJson: String): VersionMetadata? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val versionCode = obj.optInt("latestVersionCode", -1)
            val versionName = obj.optString("latestVersionName", "").trim()
            val apkUrl = obj.optString("apkUrl", "").trim()
            val releaseNotes = obj.optString("releaseNotes", "").trim()
            val validUrl = apkUrl.startsWith("https://", ignoreCase = true) ||
                apkUrl.startsWith("http://", ignoreCase = true)
            if (versionCode <= 0 || !validUrl) {
                null
            } else {
                VersionMetadata(
                    latestVersionCode = versionCode,
                    latestVersionName = versionName.ifBlank { versionCode.toString() },
                    apkUrl = apkUrl,
                    releaseNotes = releaseNotes
                )
            }
        }.getOrNull()
    }

    fun isUpdateAvailable(metadata: VersionMetadata?, currentVersionCode: Int): Boolean {
        if (metadata == null) return false
        return metadata.latestVersionCode > currentVersionCode &&
            (metadata.apkUrl.startsWith("https://", ignoreCase = true) ||
                metadata.apkUrl.startsWith("http://", ignoreCase = true))
    }

    fun evaluateGitHubSafety(
        versionJsonUrl: String,
        storeUrl: String,
        currentVersionCode: Int,
        currentVersionName: String,
        parsedMetadata: VersionMetadata? = null,
        httpStatusCode: Int? = null,
        networkError: String? = null
    ): GitHubSafetyReport {
        val jsonUrlOk = isConfiguredVersionJsonUrl(versionJsonUrl) &&
            versionJsonUrl.trim().startsWith("https://", ignoreCase = true)
        val storeUrlOk = isValidAsPlusStoreUrl(storeUrl)
        val warnings = mutableListOf<String>()
        var severity = GitHubSafetySeverity.VERIFIED
        var releaseSynced = true

        if (!jsonUrlOk) {
            severity = GitHubSafetySeverity.ERROR
            releaseSynced = false
            warnings += "GitHub version.json update URL must use a valid HTTPS repository release path (found: $versionJsonUrl)."
        }

        if (!storeUrlOk) {
            severity = GitHubSafetySeverity.ERROR
            warnings += "AS Plus Store link must point cleanly to $AS_PLUS_STORE_URL."
        }

        if (httpStatusCode != null && httpStatusCode !in 200..299) {
            if (severity == GitHubSafetySeverity.VERIFIED) {
                severity = GitHubSafetySeverity.WARNING
            }
            releaseSynced = false
            warnings += "GitHub Warning: Release endpoint returned HTTP $httpStatusCode. Ensure tag 'latest-apk' is published with version.json & APK."
        }

        if (!networkError.isNullOrBlank()) {
            if (severity == GitHubSafetySeverity.VERIFIED) {
                severity = GitHubSafetySeverity.WARNING
            }
            releaseSynced = false
            warnings += "GitHub Sync Offline: Unable to reach GitHub release ($networkError). Verify branch & release sync when online."
        }

        if (httpStatusCode in 200..299 && parsedMetadata == null) {
            severity = GitHubSafetySeverity.ERROR
            releaseSynced = false
            warnings += "GitHub Warning: Remote version.json is malformed or missing valid latestVersionCode / apkUrl."
        }

        if (parsedMetadata != null) {
            val apkUrlOk = isValidGitHubApkUrl(parsedMetadata.apkUrl)
            if (!apkUrlOk) {
                severity = GitHubSafetySeverity.ERROR
                releaseSynced = false
                warnings += "GitHub Warning: Remote apkUrl is invalid or insecure (${parsedMetadata.apkUrl})."
            }
            if (parsedMetadata.latestVersionCode < currentVersionCode) {
                if (severity == GitHubSafetySeverity.VERIFIED) {
                    severity = GitHubSafetySeverity.WARNING
                }
                releaseSynced = false
                warnings += "GitHub Sync Warning: Installed app (v$currentVersionName / Build $currentVersionCode) is ahead of GitHub release (v${parsedMetadata.latestVersionName} / Build ${parsedMetadata.latestVersionCode})."
            }
        }

        val headline = when {
            severity == GitHubSafetySeverity.ERROR ->
                "GitHub / Release Safety Error: Invalid update configuration detected."
            warnings.isNotEmpty() ->
                warnings.first()
            else ->
                "GitHub Release & AS Plus Store Sync Verified (v$currentVersionName • Build $currentVersionCode)."
        }

        return GitHubSafetyReport(
            severity = severity,
            headline = headline,
            warnings = warnings,
            isVersionJsonUrlValid = jsonUrlOk,
            isStoreUrlValid = storeUrlOk,
            isReleaseSynced = releaseSynced,
            remoteVersionCode = parsedMetadata?.latestVersionCode,
            remoteVersionName = parsedMetadata?.latestVersionName
        )
    }

    const val AS_PLUS_STORE_URL =
        "https://asplusstorepk-cloud.github.io/as-plus-store/?app=61#app-61"
}

class GithubUpdateManager(
    context: Context,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
    private val versionJsonUrlProvider: () -> String = { DEFAULT_VERSION_JSON_URL },
    private val storeUrlProvider: () -> String = { AS_PLUS_STORE_URL },
    private val currentVersionCodeProvider: () -> Int = { BuildConfig.VERSION_CODE },
    private val currentVersionNameProvider: () -> String = { BuildConfig.VERSION_NAME }
) {
    private val appContext = context.applicationContext

    fun isConfigured(): Boolean =
        VersionUpdateParser.isConfiguredVersionJsonUrl(versionJsonUrlProvider())

    fun validateStaticSafetyConfig(): GitHubSafetyReport {
        return VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = versionJsonUrlProvider().trim(),
            storeUrl = storeUrlProvider().trim(),
            currentVersionCode = currentVersionCodeProvider(),
            currentVersionName = currentVersionNameProvider()
        )
    }

    suspend fun checkForUpdate(): VersionMetadata? = checkForUpdateWithSafety().availableUpdate

    suspend fun checkForUpdateWithSafety(): GithubCheckOutcome = withContext(Dispatchers.IO) {
        val url = versionJsonUrlProvider().trim()
        val storeUrl = storeUrlProvider().trim()
        val currentCode = currentVersionCodeProvider()
        val currentName = currentVersionNameProvider()

        if (!VersionUpdateParser.isConfiguredVersionJsonUrl(url)) {
            val report = VersionUpdateParser.evaluateGitHubSafety(
                versionJsonUrl = url,
                storeUrl = storeUrl,
                currentVersionCode = currentCode,
                currentVersionName = currentName
            )
            return@withContext GithubCheckOutcome(availableUpdate = null, safetyReport = report)
        }

        try {
            val request = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.w(TAG, "Update metadata check returned HTTP ${response.code}")
                    val report = VersionUpdateParser.evaluateGitHubSafety(
                        versionJsonUrl = url,
                        storeUrl = storeUrl,
                        currentVersionCode = currentCode,
                        currentVersionName = currentName,
                        httpStatusCode = response.code
                    )
                    return@withContext GithubCheckOutcome(availableUpdate = null, safetyReport = report)
                }
                val body = response.body?.string().orEmpty()
                val parsed = VersionUpdateParser.parseVersionJson(body)
                val report = VersionUpdateParser.evaluateGitHubSafety(
                    versionJsonUrl = url,
                    storeUrl = storeUrl,
                    currentVersionCode = currentCode,
                    currentVersionName = currentName,
                    parsedMetadata = parsed,
                    httpStatusCode = response.code
                )
                val available = if (VersionUpdateParser.isUpdateAvailable(parsed, currentCode)) {
                    parsed
                } else {
                    null
                }
                GithubCheckOutcome(availableUpdate = available, safetyReport = report)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Update check skipped offline: ${e.message}")
            val report = VersionUpdateParser.evaluateGitHubSafety(
                versionJsonUrl = url,
                storeUrl = storeUrl,
                currentVersionCode = currentCode,
                currentVersionName = currentName,
                networkError = e.localizedMessage ?: e.javaClass.simpleName
            )
            GithubCheckOutcome(availableUpdate = null, safetyReport = report)
        }
    }

    suspend fun downloadApk(
        apkUrl: String,
        versionName: String,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val cleanUrl = apkUrl.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true) &&
            !cleanUrl.startsWith("http://", ignoreCase = true)
        ) {
            return@withContext Result.failure(IllegalArgumentException("Invalid APK download URL"))
        }

        val updatesDir = File(appContext.cacheDir, APK_UPDATES_DIR).apply {
            if (!exists()) mkdirs()
        }
        updatesDir.listFiles()?.forEach { oldFile ->
            runCatching { oldFile.delete() }
        }

        val safeVersion = versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "latest" }
        val finalFile = File(updatesDir, "NICH-Attendance-3-v$safeVersion.apk")
        val tempFile = File(updatesDir, "NICH-Attendance-3-v$safeVersion.apk.part")

        try {
            val request = Request.Builder()
                .url(cleanUrl)
                .header("Accept", "application/vnd.android.package-archive, application/octet-stream, */*")
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("Download failed (HTTP ${response.code})")
                    )
                }
                val body = response.body ?: return@withContext Result.failure(
                    IllegalStateException("Empty APK download response")
                )
                val totalBytes = body.contentLength()
                var downloadedBytes = 0L
                var lastReportedPercent = -1

                onProgress(0, 0L, totalBytes)

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloadedBytes += read
                            val percent = if (totalBytes > 0L) {
                                ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            } else {
                                -1
                            }
                            if (percent != lastReportedPercent || totalBytes <= 0L) {
                                lastReportedPercent = percent
                                onProgress(percent.coerceAtLeast(0), downloadedBytes, totalBytes)
                            }
                        }
                        output.fd.sync()
                    }
                }

                if (!tempFile.exists() || tempFile.length() <= 0L) {
                    runCatching { tempFile.delete() }
                    return@withContext Result.failure(
                        IllegalStateException("Downloaded APK file is empty")
                    )
                }
                if (finalFile.exists()) {
                    finalFile.delete()
                }
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }
                onProgress(100, finalFile.length(), finalFile.length())
                Result.success(finalFile)
            }
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            Result.failure(e)
        }
    }

    fun canInstallPackages(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()
    }

    fun buildUnknownAppSourcesIntent(): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildStoreUpdateIntent(): Intent {
        return Intent(
            Intent.ACTION_VIEW,
            Uri.parse(storeUrlProvider().trim().ifBlank { AS_PLUS_STORE_URL })
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    companion object {
        private const val TAG = "GithubUpdateManager"
        const val DEFAULT_VERSION_JSON_URL =
            "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/version.json"
        const val AS_PLUS_STORE_URL = VersionUpdateParser.AS_PLUS_STORE_URL
        const val APK_UPDATES_DIR = "apk_updates"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        private fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
