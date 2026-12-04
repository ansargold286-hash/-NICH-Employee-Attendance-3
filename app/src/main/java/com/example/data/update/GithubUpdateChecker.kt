package com.example.data.update

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.example.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class VersionMetadata(
    val latestVersionCode: Int,
    val latestVersionName: String,
    val apkUrl: String,
    val releaseNotes: String = "",
    val packageId: String = ""
)

data class ReleaseChangeEntry(
    val versionCode: Int,
    val versionName: String,
    val title: String,
    val summary: String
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
    val isPackageIdAligned: Boolean = true,
    val remoteVersionCode: Int? = null,
    val remoteVersionName: String? = null,
    val checkedAtMillis: Long = System.currentTimeMillis()
) {
    val hasIssues: Boolean
        get() = severity != GitHubSafetySeverity.VERIFIED || warnings.isNotEmpty()
}

data class GithubCheckOutcome(
    val availableUpdate: VersionMetadata?,
    val safetyReport: GitHubSafetyReport,
    val remoteMetadata: VersionMetadata? = availableUpdate,
    val checkErrorMessage: String? = null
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

    fun deriveGitHubLatestReleaseApiUrl(versionJsonUrl: String): String? {
        val regex = Regex(
            pattern = """^https://github\.com/([^/]+)/([^/]+)/releases/(?:download/[^/]+/[^/]+|latest/download/[^/]+)$""",
            option = RegexOption.IGNORE_CASE
        )
        val match = regex.matchEntire(versionJsonUrl.trim()) ?: return null
        val owner = match.groupValues[1]
        val repo = match.groupValues[2]
        if (owner.equals("OWNER", ignoreCase = true) || repo.equals("REPO", ignoreCase = true)) {
            return null
        }
        return "https://api.github.com/repos/$owner/$repo/releases/latest"
    }

    fun deriveGitHubReleasesListApiUrl(versionJsonUrl: String): String? {
        val latestUrl = deriveGitHubLatestReleaseApiUrl(versionJsonUrl) ?: return null
        return latestUrl.removeSuffix("/latest") + "?per_page=5"
    }

    fun appendCacheBusterIfRemoteHttps(rawUrl: String, cacheToken: Long = System.currentTimeMillis()): String {
        val url = rawUrl.trim()
        if (!url.startsWith("https://", ignoreCase = true)) return url
        if (url.contains("127.0.0.1") || url.contains("localhost")) return url
        val sep = if ('?' in url) '&' else '?'
        return "${url}${sep}_cb=${cacheToken}"
    }

    fun parseVersionJson(rawJson: String): VersionMetadata? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val obj = JSONObject(trimmed)
            val versionCode = obj.optInt("latestVersionCode", -1)
            val versionName = obj.optString("latestVersionName", "")
                .trim()
                .removePrefix("v")
                .removePrefix("V")
                .trim()
            val apkUrl = obj.optString("apkUrl", "").trim()
            val releaseNotes = obj.optString("releaseNotes", "").trim()
            val packageId = obj.optString("packageId", obj.optString("applicationId", "")).trim()
            val validUrl = apkUrl.startsWith("https://", ignoreCase = true) ||
                apkUrl.startsWith("http://", ignoreCase = true)
            if (versionCode <= 0 || !validUrl) {
                null
            } else {
                VersionMetadata(
                    latestVersionCode = versionCode,
                    latestVersionName = versionName.ifBlank { versionCode.toString() },
                    apkUrl = apkUrl,
                    releaseNotes = releaseNotes,
                    packageId = packageId
                )
            }
        }.getOrNull()
    }

    fun parseGitHubReleaseApiJson(rawJson: String, currentVersionCode: Int): VersionMetadata? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            parseSingleReleaseObject(JSONObject(trimmed), currentVersionCode)
        }.getOrNull()
    }

    fun parseGitHubReleasesListJson(
        rawJson: String,
        currentVersionCode: Int,
        currentVersionName: String = ""
    ): VersionMetadata? {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            val arr = JSONArray(trimmed)
            var best: VersionMetadata? = null
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (obj.optBoolean("draft", false)) continue
                val candidate = parseSingleReleaseObject(obj, currentVersionCode) ?: continue
                if (best == null || isHigherRelease(candidate, best)) {
                    best = candidate
                }
            }
            best
        }.getOrNull()
    }

    private fun parseSingleReleaseObject(obj: JSONObject, currentVersionCode: Int): VersionMetadata? {
        val assets = obj.optJSONArray("assets") ?: JSONArray()
        var bestApkUrl = ""
        var bestApkName = ""
        var bestApkVersion = ""
        var bestUpdatedAt = ""
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "")
            val url = asset.optString("browser_download_url", "")
            if (!name.endsWith(".apk", ignoreCase = true) ||
                !url.startsWith("https://", ignoreCase = true)
            ) {
                continue
            }
            val candidateVer = Regex("""-v([0-9]+(?:\.[0-9]+)*)""", RegexOption.IGNORE_CASE)
                .find(name)
                ?.groupValues
                ?.getOrNull(1)
                .orEmpty()
            val updatedAt = asset.optString("updated_at", "")
            val shouldSelect = when {
                bestApkUrl.isBlank() -> true
                candidateVer.isNotBlank() && bestApkVersion.isBlank() -> true
                candidateVer.isNotBlank() && bestApkVersion.isNotBlank() -> {
                    val semCmp = compareSemanticVersions(candidateVer, bestApkVersion)
                    semCmp > 0 || (semCmp == 0 && updatedAt > bestUpdatedAt)
                }
                else -> updatedAt > bestUpdatedAt
            }
            if (shouldSelect) {
                bestApkUrl = url
                bestApkName = name
                bestApkVersion = candidateVer
                bestUpdatedAt = updatedAt
            }
        }
        if (bestApkUrl.isBlank()) return null

        val tagName = obj.optString("tag_name", "").trim()
        val cleanTagVersion = tagName.removePrefix("v").removePrefix("V").trim()
        val resolvedVersionName = bestApkVersion.ifBlank {
            cleanTagVersion.takeIf { it.any(Char::isDigit) }
                ?: (currentVersionCode + 1).toString()
        }

        val bodyText = obj.optString("body", "").trim()
        val codeFromBody = Regex("""(?:versionCode|Build)\s*[:=#]?\s*([0-9]+)""", RegexOption.IGNORE_CASE)
            .find(bodyText)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
        val packageFromBody = Regex("""(?:packageId|applicationId|package)\s*[:=]\s*([a-zA-Z0-9_.]+)""", RegexOption.IGNORE_CASE)
            .find(bodyText)
            ?.groupValues
            ?.getOrNull(1)
            .orEmpty()
            .trim()
        val resolvedCode = codeFromBody ?: estimateVersionCodeFromName(
            versionName = resolvedVersionName,
            fallbackCurrentCode = currentVersionCode
        )
        return VersionMetadata(
            latestVersionCode = resolvedCode,
            latestVersionName = resolvedVersionName,
            apkUrl = bestApkUrl,
            releaseNotes = bodyText.ifBlank {
                "GitHub Release $tagName ($bestApkName)"
            },
            packageId = packageFromBody
        )
    }

    private fun isHigherRelease(candidate: VersionMetadata, currentBest: VersionMetadata): Boolean {
        if (candidate.latestVersionCode != currentBest.latestVersionCode) {
            return candidate.latestVersionCode > currentBest.latestVersionCode
        }
        return compareSemanticVersions(candidate.latestVersionName, currentBest.latestVersionName) > 0
    }

    private fun estimateVersionCodeFromName(versionName: String, fallbackCurrentCode: Int): Int {
        val parts = versionName.split('.').mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        if (parts.isEmpty()) return fallbackCurrentCode + 1
        val major = parts.getOrElse(0) { 0 }
        val minor = parts.getOrElse(1) { 0 }
        return if (major == 2 && minor == 1) {
            3
        } else if (major == 2 && minor == 0) {
            2
        } else if (major > 2 || (major == 2 && minor > 1)) {
            ((major - 2) * 10 + minor + 2).coerceAtLeast(1)
        } else {
            (major * 10 + minor).coerceAtLeast(1)
        }
    }

    fun isUpdateAvailable(
        metadata: VersionMetadata?,
        currentVersionCode: Int,
        currentVersionName: String = ""
    ): Boolean {
        if (metadata == null) return false
        val validUrl = metadata.apkUrl.startsWith("https://", ignoreCase = true) ||
            metadata.apkUrl.startsWith("http://", ignoreCase = true)
        if (!validUrl) return false
        if (metadata.latestVersionCode > currentVersionCode) return true
        if (currentVersionName.isNotBlank() &&
            metadata.latestVersionCode >= currentVersionCode &&
            compareSemanticVersions(metadata.latestVersionName, currentVersionName) > 0
        ) {
            return true
        }
        return false
    }

    internal fun compareSemanticVersions(remoteVersion: String, currentVersion: String): Int {
        val remoteParts = remoteVersion.trim()
            .removePrefix("v")
            .removePrefix("V")
            .split('.')
            .mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        val currentParts = currentVersion.trim()
            .removePrefix("v")
            .removePrefix("V")
            .split('.')
            .mapNotNull { it.takeWhile(Char::isDigit).toIntOrNull() }
        if (remoteParts.isEmpty() || currentParts.isEmpty()) return 0
        val count = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until count) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r.compareTo(c)
        }
        return 0
    }

    fun evaluateGitHubSafety(
        versionJsonUrl: String,
        storeUrl: String,
        currentVersionCode: Int,
        currentVersionName: String,
        parsedMetadata: VersionMetadata? = null,
        httpStatusCode: Int? = null,
        networkError: String? = null,
        activePackageId: String = EXPECTED_PACKAGE_ID,
        expectedPackageId: String = EXPECTED_PACKAGE_ID
    ): GitHubSafetyReport {
        val jsonUrlOk = isConfiguredVersionJsonUrl(versionJsonUrl) &&
            versionJsonUrl.trim().startsWith("https://", ignoreCase = true)
        val storeUrlOk = isValidAsPlusStoreUrl(storeUrl)
        val warnings = mutableListOf<String>()
        var severity = GitHubSafetySeverity.VERIFIED
        var releaseSynced = true
        var packageAligned = true

        val cleanActivePackage = activePackageId.trim()
        val cleanExpectedPackage = expectedPackageId.trim()
        if (cleanActivePackage.isBlank() ||
            (cleanExpectedPackage.isNotBlank() && cleanActivePackage != cleanExpectedPackage)
        ) {
            packageAligned = false
            releaseSynced = false
            severity = GitHubSafetySeverity.WARNING
            warnings += "GitHub Package Warning: Active package ($cleanActivePackage) does not match expected package ($cleanExpectedPackage)."
        }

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
            warnings += when (httpStatusCode) {
                401, 403 -> "GitHub Warning: HTTP $httpStatusCode — Repository may be Private or rate-limited. Set GitHub repository to Public so Android devices can fetch releases without auth."
                404 -> "GitHub Warning: Release endpoint returned HTTP 404. Ensure GitHub repo is Public and tag 'latest-apk' has version.json & .apk asset uploaded."
                else -> "GitHub Warning: Release endpoint returned HTTP $httpStatusCode. Verify GitHub Actions build & release assets."
            }
        }

        if (!networkError.isNullOrBlank()) {
            if (severity == GitHubSafetySeverity.VERIFIED) {
                severity = GitHubSafetySeverity.WARNING
            }
            releaseSynced = false
            warnings += "GitHub Sync Offline: Unable to reach GitHub release ($networkError). Verify internet connection and public release sync."
        }

        if (httpStatusCode in 200..299 && parsedMetadata == null) {
            severity = GitHubSafetySeverity.ERROR
            releaseSynced = false
            warnings += "GitHub Warning: Remote version.json is malformed or missing valid latestVersionCode / apkUrl."
        }

        if (parsedMetadata != null) {
            val remotePackage = parsedMetadata.packageId.trim()
            if (remotePackage.isNotBlank() && cleanActivePackage.isNotBlank() && remotePackage != cleanActivePackage) {
                packageAligned = false
                releaseSynced = false
                if (severity == GitHubSafetySeverity.VERIFIED) {
                    severity = GitHubSafetySeverity.WARNING
                }
                warnings += "GitHub Package Mismatch: Remote release package ($remotePackage) does not match installed app ($cleanActivePackage)."
            }
            val apkUrlOk = isValidGitHubApkUrl(parsedMetadata.apkUrl)
            if (!apkUrlOk) {
                severity = GitHubSafetySeverity.ERROR
                releaseSynced = false
                warnings += "GitHub Warning: Remote apkUrl is invalid or insecure (${parsedMetadata.apkUrl})."
            }
            val fileVersionMatch = Regex("""-v([0-9]+(?:\.[0-9]+)*)-debug\.apk""", RegexOption.IGNORE_CASE)
                .find(parsedMetadata.apkUrl)
                ?.groupValues
                ?.getOrNull(1)
            val normalizedMetaVersion = parsedMetadata.latestVersionName
                .trim()
                .removePrefix("v")
                .removePrefix("V")
            if (fileVersionMatch != null &&
                !fileVersionMatch.equals(normalizedMetaVersion, ignoreCase = true)
            ) {
                if (severity == GitHubSafetySeverity.VERIFIED) {
                    severity = GitHubSafetySeverity.WARNING
                }
                releaseSynced = false
                warnings += "GitHub Warning: version.json v$normalizedMetaVersion does not match APK filename v$fileVersionMatch."
            }
            if (parsedMetadata.latestVersionCode < currentVersionCode) {
                if (severity == GitHubSafetySeverity.VERIFIED) {
                    severity = GitHubSafetySeverity.WARNING
                }
                releaseSynced = false
                warnings += "GitHub Sync Warning: Installed app (v${currentVersionName.removePrefix("v").removePrefix("V")} / Build $currentVersionCode) is ahead of GitHub release (v$normalizedMetaVersion / Build ${parsedMetadata.latestVersionCode})."
            }
        }

        val cleanDisplayVersion = currentVersionName.trim().removePrefix("v").removePrefix("V")
        val headline = when {
            severity == GitHubSafetySeverity.ERROR ->
                "GitHub / Release Safety Error: Invalid update configuration detected."
            warnings.isNotEmpty() ->
                warnings.first()
            else ->
                "GitHub Release & AS Plus Store Sync Verified (v$cleanDisplayVersion • Build $currentVersionCode • $cleanActivePackage)."
        }

        return GitHubSafetyReport(
            severity = severity,
            headline = headline,
            warnings = warnings,
            isVersionJsonUrlValid = jsonUrlOk,
            isStoreUrlValid = storeUrlOk,
            isReleaseSynced = releaseSynced,
            isPackageIdAligned = packageAligned,
            remoteVersionCode = parsedMetadata?.latestVersionCode,
            remoteVersionName = parsedMetadata?.latestVersionName
        )
    }

    fun formatBilingualNetworkError(reason: String, httpCode: Int? = null): String {
        val ur = when (httpCode) {
            401, 403 -> "گٹ ہب ریپوزٹری پرائیویٹ ہے یا رسائی بلاک ہے۔ براہِ کرم ریپو کو پبلک کریں اور دوبارہ کوشش کریں۔"
            404 -> "گٹ ہب ریلیز یا APK فائل نہیں ملی۔ براہِ کرم ریلیز چیک کریں اور دوبارہ کوشش کریں۔"
            else -> "انٹرنیٹ کنکشن ٹوٹ گیا یا سرور سے رابطہ نہیں ہو سکا۔ براہِ کرم انٹرنیٹ چیک کر کے دوبارہ کوشش کریں۔"
        }
        return "$ur\n$reason"
    }

    const val EXPECTED_PACKAGE_ID = "com.aistudio.nichattendance.bndjkp"
    const val AS_PLUS_STORE_URL =
        "https://asplusstorepk-cloud.github.io/as-plus-store/?app=61#app-61"
}

class GithubUpdateManager(
    context: Context,
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
    private val versionJsonUrlProvider: () -> String = { DEFAULT_VERSION_JSON_URL },
    private val storeUrlProvider: () -> String = { AS_PLUS_STORE_URL },
    private val currentVersionCodeProvider: () -> Int = { BuildConfig.VERSION_CODE },
    private val currentVersionNameProvider: () -> String = { BuildConfig.VERSION_NAME },
    private val targetPackageNameProvider: () -> String = { context.applicationContext.packageName },
    private val installedPackageChecker: ((String) -> Boolean)? = null
) {
    private val appContext = context.applicationContext

    fun isConfigured(): Boolean =
        VersionUpdateParser.isConfiguredVersionJsonUrl(versionJsonUrlProvider())

    fun validateStaticSafetyConfig(): GitHubSafetyReport {
        return VersionUpdateParser.evaluateGitHubSafety(
            versionJsonUrl = versionJsonUrlProvider().trim(),
            storeUrl = storeUrlProvider().trim(),
            currentVersionCode = currentVersionCodeProvider(),
            currentVersionName = currentVersionNameProvider(),
            activePackageId = targetPackageNameProvider(),
            expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
        )
    }

    suspend fun checkForUpdate(): VersionMetadata? = checkForUpdateWithSafety().availableUpdate

    suspend fun checkForUpdateWithSafety(): GithubCheckOutcome = withContext(Dispatchers.IO) {
        val url = versionJsonUrlProvider().trim()
        val storeUrl = storeUrlProvider().trim()
        val currentCode = currentVersionCodeProvider()
        val currentName = currentVersionNameProvider()
        val activePkg = targetPackageNameProvider()

        if (!VersionUpdateParser.isConfiguredVersionJsonUrl(url)) {
            val report = VersionUpdateParser.evaluateGitHubSafety(
                versionJsonUrl = url,
                storeUrl = storeUrl,
                currentVersionCode = currentCode,
                currentVersionName = currentName,
                activePackageId = activePkg,
                expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
            )
            return@withContext GithubCheckOutcome(
                availableUpdate = null,
                safetyReport = report,
                remoteMetadata = null,
                checkErrorMessage = VersionUpdateParser.formatBilingualNetworkError(
                    reason = "GitHub update URL is not configured or invalid."
                )
            )
        }

        try {
            val requestUrl = VersionUpdateParser.appendCacheBusterIfRemoteHttps(url)
            val request = Request.Builder()
                .url(requestUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Accept", "application/json")
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val body = response.body?.string().orEmpty()
                    val parsed = VersionUpdateParser.parseVersionJson(body)
                    val effectiveMeta = if (VersionUpdateParser.isUpdateAvailable(parsed, currentCode, currentName)) {
                        parsed
                    } else {
                        val apiNewer = tryFetchGitHubLatestReleaseFallback(url, currentCode, currentName)
                        if (apiNewer != null && VersionUpdateParser.isUpdateAvailable(apiNewer, currentCode, currentName)) {
                            apiNewer
                        } else {
                            parsed
                        }
                    }
                    val report = VersionUpdateParser.evaluateGitHubSafety(
                        versionJsonUrl = url,
                        storeUrl = storeUrl,
                        currentVersionCode = currentCode,
                        currentVersionName = currentName,
                        parsedMetadata = effectiveMeta,
                        httpStatusCode = response.code,
                        activePackageId = activePkg,
                        expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
                    )
                    val available = if (VersionUpdateParser.isUpdateAvailable(effectiveMeta, currentCode, currentName)) {
                        effectiveMeta
                    } else {
                        null
                    }
                    val parseError = if (effectiveMeta == null) {
                        VersionUpdateParser.formatBilingualNetworkError(
                            reason = "GitHub version.json is malformed or missing valid latestVersionCode/apkUrl."
                        )
                    } else {
                        null
                    }
                    return@withContext GithubCheckOutcome(
                        availableUpdate = available,
                        safetyReport = report,
                        remoteMetadata = effectiveMeta,
                        checkErrorMessage = parseError
                    )
                }

                // Zero-backend fallback: if version.json is missing/404 on a GitHub repo URL,
                // inspect GitHub's public /releases/latest and /releases APIs directly for an attached .apk asset.
                if (response.code == 404 || response.code == 403) {
                    val apiFallback = tryFetchGitHubLatestReleaseFallback(url, currentCode, currentName)
                    if (apiFallback != null) {
                        val fallbackReport = VersionUpdateParser.evaluateGitHubSafety(
                            versionJsonUrl = url,
                            storeUrl = storeUrl,
                            currentVersionCode = currentCode,
                            currentVersionName = currentName,
                            parsedMetadata = apiFallback,
                            httpStatusCode = 200,
                            activePackageId = activePkg,
                            expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
                        )
                        val available = if (VersionUpdateParser.isUpdateAvailable(apiFallback, currentCode, currentName)) {
                            apiFallback
                        } else {
                            null
                        }
                        return@withContext GithubCheckOutcome(
                            availableUpdate = available,
                            safetyReport = fallbackReport,
                            remoteMetadata = apiFallback,
                            checkErrorMessage = null
                        )
                    }
                }

                Log.w(TAG, "Update metadata check returned HTTP ${response.code}")
                val report = VersionUpdateParser.evaluateGitHubSafety(
                    versionJsonUrl = url,
                    storeUrl = storeUrl,
                    currentVersionCode = currentCode,
                    currentVersionName = currentName,
                    httpStatusCode = response.code,
                    activePackageId = activePkg,
                    expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
                )
                return@withContext GithubCheckOutcome(
                    availableUpdate = null,
                    safetyReport = report,
                    remoteMetadata = null,
                    checkErrorMessage = VersionUpdateParser.formatBilingualNetworkError(
                        reason = "GitHub release metadata check failed (HTTP ${response.code}).",
                        httpCode = response.code
                    )
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Update check skipped offline: ${e.message}")
            val friendlyReason = when (e) {
                is SocketTimeoutException -> "Connection timed out while checking GitHub updates."
                is UnknownHostException -> "No internet connection or GitHub unreachable."
                else -> e.localizedMessage ?: "Network error while checking GitHub updates."
            }
            val report = VersionUpdateParser.evaluateGitHubSafety(
                versionJsonUrl = url,
                storeUrl = storeUrl,
                currentVersionCode = currentCode,
                currentVersionName = currentName,
                networkError = friendlyReason,
                activePackageId = activePkg,
                expectedPackageId = VersionUpdateParser.EXPECTED_PACKAGE_ID
            )
            GithubCheckOutcome(
                availableUpdate = null,
                safetyReport = report,
                remoteMetadata = null,
                checkErrorMessage = VersionUpdateParser.formatBilingualNetworkError(reason = friendlyReason)
            )
        }
    }

    private fun tryFetchGitHubLatestReleaseFallback(
        versionJsonUrl: String,
        currentCode: Int,
        currentName: String
    ): VersionMetadata? {
        val latestApiUrl = VersionUpdateParser.deriveGitHubLatestReleaseApiUrl(versionJsonUrl)
        val latestMeta = if (latestApiUrl != null) {
            runCatching {
                val req = Request.Builder()
                    .url(latestApiUrl)
                    .cacheControl(CacheControl.FORCE_NETWORK)
                    .header("Accept", "application/vnd.github+json")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()
                okHttpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val json = resp.body?.string().orEmpty()
                    VersionUpdateParser.parseGitHubReleaseApiJson(json, currentCode)
                }
            }.getOrNull()
        } else {
            null
        }
        if (latestMeta != null && VersionUpdateParser.isUpdateAvailable(latestMeta, currentCode, currentName)) {
            return latestMeta
        }

        val listApiUrl = VersionUpdateParser.deriveGitHubReleasesListApiUrl(versionJsonUrl) ?: return latestMeta
        val listMeta = runCatching {
            val req = Request.Builder()
                .url(listApiUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Accept", "application/vnd.github+json")
                .header("Cache-Control", "no-cache")
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val json = resp.body?.string().orEmpty()
                VersionUpdateParser.parseGitHubReleasesListJson(json, currentCode, currentName)
            }
        }.getOrNull()

        return if (listMeta != null && VersionUpdateParser.isUpdateAvailable(listMeta, currentCode, currentName)) {
            listMeta
        } else {
            latestMeta ?: listMeta
        }
    }

    fun cleanUpIncompleteUpdateFiles() {
        val updatesDir = File(appContext.cacheDir, APK_UPDATES_DIR)
        if (!updatesDir.exists()) return
        updatesDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".part", ignoreCase = true) ||
                (file.name.endsWith(".apk", ignoreCase = true) &&
                    (file.length() < MIN_VALID_APK_BYTES || !hasZipMagicHeader(file)))
            ) {
                runCatching { file.delete() }
            }
        }
    }

    suspend fun downloadApk(
        apkUrl: String,
        versionName: String,
        expectedPackageOverride: String? = null,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val cleanUrl = apkUrl.trim()
        if (!cleanUrl.startsWith("https://", ignoreCase = true) &&
            !cleanUrl.startsWith("http://", ignoreCase = true)
        ) {
            return@withContext Result.failure(
                IllegalArgumentException(
                    VersionUpdateParser.formatBilingualNetworkError("Invalid APK download URL.")
                )
            )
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
                .header("Cache-Control", "no-cache")
                .get()
                .build()
            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException(
                            VersionUpdateParser.formatBilingualNetworkError(
                                reason = "APK download failed (HTTP ${response.code}).",
                                httpCode = response.code
                            )
                        )
                    )
                }
                val body = response.body ?: return@withContext Result.failure(
                    IllegalStateException(
                        VersionUpdateParser.formatBilingualNetworkError("Empty APK download response.")
                    )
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

                if (totalBytes > 0L && tempFile.length() != totalBytes) {
                    runCatching { tempFile.delete() }
                    return@withContext Result.failure(
                        IllegalStateException(
                            VersionUpdateParser.formatBilingualNetworkError(
                                "Downloaded APK size mismatch (${tempFile.length()} / $totalBytes bytes)."
                            )
                        )
                    )
                }

                if (!tempFile.exists() || tempFile.length() < MIN_VALID_APK_BYTES || !hasZipMagicHeader(tempFile)) {
                    runCatching { tempFile.delete() }
                    return@withContext Result.failure(
                        IllegalStateException("Downloaded file is not a valid Android APK package.")
                    )
                }
                if (finalFile.exists()) {
                    finalFile.delete()
                }
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }
                val integrityIssue = verifyApkIntegrity(finalFile, expectedPackageOverride)
                if (integrityIssue != null) {
                    runCatching { finalFile.delete() }
                    return@withContext Result.failure(IllegalStateException(integrityIssue))
                }
                onProgress(100, finalFile.length(), finalFile.length())
                Result.success(finalFile)
            }
        } catch (ce: CancellationException) {
            runCatching { tempFile.delete() }
            cleanUpIncompleteUpdateFiles()
            throw ce
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            runCatching {
                if (finalFile.exists() && finalFile.length() < MIN_VALID_APK_BYTES) {
                    finalFile.delete()
                }
            }
            cleanUpIncompleteUpdateFiles()
            val friendlyReason = when (e) {
                is SocketTimeoutException -> "Download timed out. Check connection and tap Retry."
                is UnknownHostException -> "Internet disconnected during download. Reconnect and tap Retry."
                else -> e.localizedMessage ?: "APK download interrupted."
            }
            Result.failure(
                IllegalStateException(
                    VersionUpdateParser.formatBilingualNetworkError(friendlyReason),
                    e
                )
            )
        } finally {
            if (tempFile.exists()) {
                runCatching { tempFile.delete() }
            }
        }
    }

    fun verifyApkIntegrity(apkFile: File, expectedPackageOverride: String? = null): String? {
        if (!apkFile.exists() || apkFile.length() < MIN_VALID_APK_BYTES || !hasZipMagicHeader(apkFile)) {
            return "Downloaded APK file is incomplete or corrupted."
        }
        val archiveInfo = readArchivePackageInfo(apkFile) ?: return null
        val expectedPackage = expectedPackageOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetPackageNameProvider()
        if (archiveInfo.packageName != expectedPackage) {
            return "Package ID mismatch (${archiveInfo.packageName} != $expectedPackage). Install blocked to avoid 'App not installed' error."
        }
        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        val installedCode = currentVersionCodeProvider().toLong()
        if (archiveVersionCode in 1L until installedCode) {
            return "Downloaded APK build ($archiveVersionCode) is older than installed build ($installedCode)."
        }
        return null
    }

    fun verifyApkCompatibility(apkFile: File, expectedPackageOverride: String? = null): String? {
        val integrityIssue = verifyApkIntegrity(apkFile, expectedPackageOverride)
        if (integrityIssue != null) {
            return integrityIssue
        }
        val targetPackage = expectedPackageOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetPackageNameProvider()
        if (isExistingPackageInstalled(targetPackage)) {
            val archiveInfo = readArchivePackageInfo(apkFile) ?: return null
            val signingMismatch = checkSigningMismatchIfAvailable(archiveInfo, targetPackage)
            if (signingMismatch != null) {
                return signingMismatch
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    private fun readArchivePackageInfo(apkFile: File): PackageInfo? {
        val pm = appContext.packageManager
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(
                        (PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES).toLong()
                    )
                ) ?: pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.PackageInfoFlags.of(0L)
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageArchiveInfo(
                    apkFile.absolutePath,
                    PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                ) ?: pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            } else {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.GET_SIGNATURES)
                    ?: pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            }
        }.getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun checkSigningMismatchIfAvailable(
        archiveInfo: PackageInfo,
        targetPackage: String = appContext.packageName
    ): String? {
        val archiveDigests = extractSigningSha256Digests(archiveInfo)
        if (archiveDigests.isEmpty()) return null
        val installedInfo = runCatching {
            val pm = appContext.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    targetPackage,
                    PackageManager.PackageInfoFlags.of(
                        (PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES).toLong()
                    )
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pm.getPackageInfo(
                    targetPackage,
                    PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
                )
            } else {
                pm.getPackageInfo(targetPackage, PackageManager.GET_SIGNATURES)
            }
        }.getOrNull() ?: return null
        val installedDigests = extractSigningSha256Digests(installedInfo)
        if (installedDigests.isEmpty()) return null

        return if (archiveDigests.intersect(installedDigests).isEmpty()) {
            "Signing certificate mismatch with installed app. Keep consistent signing key so over-the-top updates install cleanly."
        } else {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSigningSha256Digests(pkgInfo: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            if (signingInfo != null) {
                if (signingInfo.hasMultipleSigners()) signingInfo.apkContentsSigners
                else signingInfo.signingCertificateHistory
            } else {
                pkgInfo.signatures
            }
        } else {
            pkgInfo.signatures
        } ?: return emptySet()

        val md = MessageDigest.getInstance("SHA-256")
        return signatures.mapNotNull { sig ->
            runCatching {
                md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }.getOrNull()
        }.toSet()
    }

    fun canInstallPackages(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            appContext.packageManager.canRequestPackageInstalls()
    }

    fun buildUnknownAppSourcesIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${appContext.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    @Suppress("DEPRECATION")
    fun isExistingPackageInstalled(packageNameOverride: String? = null): Boolean {
        val pkgName = packageNameOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetPackageNameProvider()
        installedPackageChecker?.let { checker ->
            return checker(pkgName)
        }
        return runCatching {
            val pm = appContext.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkgName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                pm.getPackageInfo(pkgName, 0)
            }
            true
        }.getOrDefault(false)
    }

    @Suppress("DEPRECATION")
    fun buildUninstallOldAppIntent(
        forActivityResult: Boolean = true,
        packageNameOverride: String? = null
    ): Intent {
        val pkgName = packageNameOverride?.trim()?.takeIf { it.isNotEmpty() }
            ?: targetPackageNameProvider()
        val packageUri = Uri.parse("package:$pkgName")
        val deleteIntent = Intent(Intent.ACTION_DELETE, packageUri).apply {
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
            if (!forActivityResult) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        if (deleteIntent.resolveActivity(appContext.packageManager) != null) {
            return deleteIntent
        }
        return Intent(Intent.ACTION_UNINSTALL_PACKAGE, packageUri).apply {
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
            if (!forActivityResult) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    fun buildInstallApkIntent(apkFile: File): Intent {
        val contentUri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, APK_MIME_TYPE)
            clipData = ClipData.newRawUri("APK Update", contentUri)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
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

    private fun hasZipMagicHeader(file: File): Boolean {
        return runCatching {
            FileInputStream(file).use { stream ->
                val header = ByteArray(4)
                val read = stream.read(header)
                read == 4 &&
                    header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "GithubUpdateManager"
        private const val MIN_VALID_APK_BYTES = 100L
        const val DEFAULT_VERSION_JSON_URL =
            "https://github.com/nich-attendance/nich-attendance-3/releases/download/latest-apk/version.json"
        const val AS_PLUS_STORE_URL = VersionUpdateParser.AS_PLUS_STORE_URL
        const val APK_UPDATES_DIR = "apk_updates"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        val RELEASE_HISTORY: List<ReleaseChangeEntry> = listOf(
            ReleaseChangeEntry(
                versionCode = 12,
                versionName = "2.1.0",
                title = "Current Release • v2.1.0 (Build 12)",
                summary = "New standalone package ID (com.aistudio.nichattendance.bndjkp) installing separately without conflicts, keeping active GitHub release update check and download/install flow intact."
            ),
            ReleaseChangeEntry(
                versionCode = 11,
                versionName = "2.9",
                title = "Previous Update • v2.9 (Build 11)",
                summary = "New standalone package ID (com.aistudio.nichattendance.qvmwtb) installing separately without conflicts, keeping active GitHub release update check and all existing features intact."
            ),
            ReleaseChangeEntry(
                versionCode = 10,
                versionName = "2.8",
                title = "Previous Update • v2.8 (Build 10)",
                summary = "New standalone package ID (com.aistudio.nichattendance.hxkmpv) installing separately without conflicts, with active GitHub release update check and in-app update prompt."
            ),
            ReleaseChangeEntry(
                versionCode = 9,
                versionName = "2.7",
                title = "Previous Update • v2.7 (Build 9)",
                summary = "New standalone package ID (com.aistudio.nichattendance.rtyvnq) installing separately alongside v2.6 without conflicts, keeping unrestricted screenshots and all existing features intact."
            ),
            ReleaseChangeEntry(
                versionCode = 8,
                versionName = "2.6",
                title = "Previous Update • v2.6 (Build 8)",
                summary = "New standalone package ID (com.aistudio.nichattendance.mpxwzt) installing alongside v2.5 without conflicts, and removed all screenshot restrictions across every screen, camera scanner, dialog, and sheet."
            ),
            ReleaseChangeEntry(
                versionCode = 7,
                versionName = "2.5",
                title = "Previous Update • v2.5 (Build 7)",
                summary = "New standalone package ID (com.aistudio.nichattendance.kqnrzp) installing alongside older versions without package conflicts, GitHub release/update sync alignment, Uninstall-first APK update, and 15-day cycle intact."
            ),
            ReleaseChangeEntry(
                versionCode = 6,
                versionName = "2.4",
                title = "Previous Update • v2.4 (Build 6)",
                summary = "Guided Uninstall Old App -> Install New APK update flow (ACTION_DELETE -> FileProvider Install Update Now) preventing package conflicts, plus FLAG_SECURE, unified signing, and 15-day flow."
            ),
            ReleaseChangeEntry(
                versionCode = 5,
                versionName = "2.3",
                title = "Previous Update • v2.3 (Build 5)",
                summary = "Unified signing key enforcement for smooth over-the-top GitHub APK updates, FLAG_SECURE screen capture protection, 15-day flow, and all biometric/CNIC/PDF features intact."
            ),
            ReleaseChangeEntry(
                versionCode = 4,
                versionName = "2.2",
                title = "Previous Update • v2.2 (Build 4)",
                summary = "Screen capture, screenshot, screen recording & casting protection (FLAG_SECURE) across all screens, camera scanners, dialogs, and sheets; automated GitHub updates & 15-day flow intact."
            ),
            ReleaseChangeEntry(
                versionCode = 3,
                versionName = "2.1",
                title = "Previous Update • v2.1 (Build 3)",
                summary = "GitHub automated update sync, App Logo update checker with in-app APK downloader & direct install, bilingual Retry handling, and fixed package/signing consistency."
            ),
            ReleaseChangeEntry(
                versionCode = 2,
                versionName = "2.0",
                title = "Previous Update • v2.0 (Build 2)",
                summary = "Center-frame face liveness & anti-spoofing, duplicate Check-In/Out voice guard, live GPS & CNIC/face photos in PDFs, and 15-day midnight notifications."
            )
        )

        private fun defaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
